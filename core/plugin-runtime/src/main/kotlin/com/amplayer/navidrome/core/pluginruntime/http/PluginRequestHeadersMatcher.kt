package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.source.HostAllowlistMatcher
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import java.util.Locale

/**
 * Result of validating plugin-declared `requestHeaders` rules at script inspection time.
 */
data class ValidatedRequestHeaderRules(
    val rules: List<PluginRequestHeaderRule>,
    val warnings: List<String>,
)

/**
 * Validates declarative `requestHeaders` rules, resolves `{var:<key>}` and `{storage:<key>}`
 * placeholders at media request time, merges stream headers, and expands `{size}` cover templates.
 */
object PluginRequestHeadersMatcher {

    const val DEFAULT_ARTWORK_SIZE_PX: Int = 640
    private const val MIN_ARTWORK_SIZE_PX: Int = 64
    private const val MAX_ARTWORK_SIZE_PX: Int = 4096

    private val PLACEHOLDER_REGEX = Regex("""\{(var|storage):([^{}\s]+)\}""")
    private val SIZE_PLACEHOLDER_REGEX = Regex("""(?i)\{size\}|%7Bsize%7D""")

    /**
     * Validates and sanitizes raw declarative `requestHeaders` rules:
     * - Rejects bare `*` wildcard hosts and malformed host patterns.
     * - Rejects forbidden framing/hop-by-hop headers (`Host`, `Content-Length`, etc.) and CR/LF/NUL injection.
     * - Ensures every rule host stays within the plugin's allowed/declared host scope.
     */
    fun validateRules(
        rawRules: List<PluginRequestHeaderRule>,
        declaredDomains: Collection<String>,
        networkPolicy: PluginNetworkPolicy,
        language: String = "en",
    ): ValidatedRequestHeaderRules {
        if (rawRules.isEmpty()) return ValidatedRequestHeaderRules(emptyList(), emptyList())
        val isZh = language.startsWith("zh", ignoreCase = true)

        val normalizedPolicy = networkPolicy.normalized()
        val scopePatterns = if (normalizedPolicy.isRestricted) {
            normalizedPolicy.allowedHosts
        } else {
            buildList {
                declaredDomains.mapNotNullTo(this) {
                    HostAllowlistMatcher.normalizePattern(it, allowWildcardAll = true)
                }
                addAll(normalizedPolicy.allowedHosts)
            }.distinct()
        }

        val validRules = ArrayList<PluginRequestHeaderRule>()
        val warnings = ArrayList<String>()

        for ((index, rule) in rawRules.withIndex()) {
            val validKinds = rule.kinds
            if (validKinds.isEmpty()) {
                warnings.add(
                    if (isZh) {
                        "requestHeaders[$index] 缺少有效 kinds（仅支持 image/audio），已忽略"
                    } else {
                        "requestHeaders[$index] is missing valid kinds (only image/audio are supported); ignored"
                    },
                )
                continue
            }

            val validHosts = ArrayList<String>()
            for (rawHost in rule.hosts) {
                val trimmed = rawHost.trim()
                if (trimmed == "*") {
                    warnings.add(
                        if (isZh) {
                            "requestHeaders[$index] 禁止使用通配主机 '*'，已拦截"
                        } else {
                            "requestHeaders[$index] must not use wildcard host '*'; blocked"
                        },
                    )
                    continue
                }
                val normalizedPattern = HostAllowlistMatcher.normalizePattern(trimmed, allowWildcardAll = false)
                if (normalizedPattern == null) {
                    warnings.add(
                        if (isZh) {
                            "requestHeaders[$index] 包含无效主机模式 '$rawHost'，已忽略"
                        } else {
                            "requestHeaders[$index] contains invalid host pattern '$rawHost'; ignored"
                        },
                    )
                    continue
                }
                if (!isHostPatternWithinScope(normalizedPattern, scopePatterns, normalizedPolicy.isRestricted)) {
                    warnings.add(
                        if (isZh) {
                            "requestHeaders[$index] 主机 '$normalizedPattern' 超出插件声明或允许域范围，已拦截"
                        } else {
                            "requestHeaders[$index] host '$normalizedPattern' is outside declared/allowed domains; blocked"
                        },
                    )
                    continue
                }
                if (normalizedPattern !in validHosts) {
                    validHosts.add(normalizedPattern)
                }
            }
            if (validHosts.isEmpty()) continue

            val safeHeaders = LinkedHashMap<String, String>()
            for ((rawName, rawValue) in rule.headers) {
                val name = rawName.trim()
                if (!PluginRequestHeaderRule.isSafeHeader(name, rawValue)) {
                    warnings.add(
                        if (isZh) {
                            "requestHeaders[$index] 包含不安全或禁止的请求头 '$rawName'，已拦截"
                        } else {
                            "requestHeaders[$index] contains unsafe or forbidden header '$rawName'; blocked"
                        },
                    )
                    continue
                }
                safeHeaders[name] = rawValue
            }
            if (safeHeaders.isEmpty()) continue

            validRules.add(
                PluginRequestHeaderRule(
                    hosts = validHosts,
                    kinds = validKinds,
                    headers = safeHeaders,
                ),
            )
        }

        return ValidatedRequestHeaderRules(rules = validRules, warnings = warnings)
    }

    /**
     * Resolves all matching declarative headers for [url] and [kind].
     *
     * Any header template containing `{var:<key>}` or `{storage:<key>}` whose placeholder resolves
     * to null or blank is omitted entirely rather than emitting a broken/empty auth header.
     */
    fun resolveHeaders(
        url: String,
        kind: PluginRequestHeaderKind,
        rules: List<PluginRequestHeaderRule>,
        userVariables: Map<String, String> = emptyMap(),
        storageLookup: (String) -> String? = { null },
    ): Map<String, String> {
        if (rules.isEmpty()) return emptyMap()
        val host = HostAllowlistMatcher.extractHost(url) ?: return emptyMap()

        val resolved = LinkedHashMap<String, String>()
        val lowerToCanonicalName = HashMap<String, String>()

        for (rule in rules) {
            if (!rule.matches(host, kind)) continue
            for ((rawName, template) in rule.headers) {
                val name = rawName.trim()
                if (!PluginRequestHeaderRule.isSafeHeader(name, template)) continue
                val rendered = renderTemplate(template, userVariables, storageLookup) ?: continue
                if (rendered.isBlank()) continue
                if (!PluginRequestHeaderRule.isSafeHeader(name, rendered)) continue

                val lower = name.lowercase(Locale.ROOT)
                val existingKey = lowerToCanonicalName[lower]
                if (existingKey != null && existingKey != name) {
                    resolved.remove(existingKey)
                }
                lowerToCanonicalName[lower] = name
                resolved[name] = rendered
            }
        }
        return resolved
    }

    /**
     * Merges declarative [defaults] with plugin-returned [overrides]; explicit plugin headers
     * always take precedence (case-insensitive header name comparison).
     */
    fun mergeHeaders(
        defaults: Map<String, String>,
        overrides: Map<String, String>,
    ): Map<String, String> {
        if (defaults.isEmpty()) return overrides
        if (overrides.isEmpty()) return defaults

        val merged = LinkedHashMap<String, String>()
        val lowerToKey = HashMap<String, String>()
        for ((k, v) in defaults) {
            val trimmed = k.trim()
            if (trimmed.isEmpty()) continue
            lowerToKey[trimmed.lowercase(Locale.ROOT)] = trimmed
            merged[trimmed] = v
        }
        for ((k, v) in overrides) {
            val trimmed = k.trim()
            if (trimmed.isEmpty()) continue
            val lower = trimmed.lowercase(Locale.ROOT)
            val prevKey = lowerToKey[lower]
            if (prevKey != null && prevKey != trimmed) {
                merged.remove(prevKey)
            }
            lowerToKey[lower] = trimmed
            merged[trimmed] = v
        }
        return merged
    }

    /**
     * Substitutes `{size}` and `%7Bsize%7D` placeholders in a plugin cover artwork URL with a
     * normalized pixel dimension (defaulting to [DEFAULT_ARTWORK_SIZE_PX] = `640`).
     */
    fun substituteArtworkSize(url: String, sizePx: Int?): String {
        if (!SIZE_PLACEHOLDER_REGEX.containsMatchIn(url)) return url
        val normalized = normalizeArtworkSizePx(sizePx)
        return SIZE_PLACEHOLDER_REGEX.replace(url, normalized.toString())
    }

    fun normalizeArtworkSizePx(sizePx: Int?): Int =
        if (sizePx == null || sizePx <= 0) {
            DEFAULT_ARTWORK_SIZE_PX
        } else {
            sizePx.coerceIn(MIN_ARTWORK_SIZE_PX, MAX_ARTWORK_SIZE_PX)
        }

    private fun renderTemplate(
        template: String,
        userVariables: Map<String, String>,
        storageLookup: (String) -> String?,
    ): String? {
        if (!template.contains('{')) return template
        var missing = false
        val replaced = PLACEHOLDER_REGEX.replace(template) { match ->
            val kind = match.groupValues[1]
            val key = match.groupValues[2]
            val value = when (kind) {
                "var" -> userVariables[key]?.takeIf { it.isNotBlank() }
                "storage" -> storageLookup(key)?.takeIf { it.isNotBlank() }
                else -> null
            }
            if (value == null) {
                missing = true
                ""
            } else {
                value
            }
        }
        return if (missing) null else replaced
    }

    private fun isHostPatternWithinScope(
        rulePattern: String,
        scopePatterns: List<String>,
        strictPolicyScope: Boolean,
    ): Boolean {
        if (scopePatterns.isEmpty()) return false
        if ("*" in scopePatterns) return true

        if (rulePattern.startsWith("*.")) {
            val base = rulePattern.removePrefix("*.")
            return scopePatterns.any { scope ->
                when {
                    scope == rulePattern -> true
                    scope.startsWith("*.") ->
                        HostAllowlistMatcher.matchesPattern(base, scope, allowWildcardAll = false)
                    !strictPolicyScope ->
                        scope == base || HostAllowlistMatcher.matchesPattern(scope, rulePattern, allowWildcardAll = false)
                    else -> false
                }
            }
        }

        if (HostAllowlistMatcher.matchesAnyPattern(rulePattern, scopePatterns, allowWildcardAll = true)) {
            return true
        }
        if (!strictPolicyScope) {
            return scopePatterns.any { scope ->
                !scope.startsWith("*.") && rulePattern.endsWith(".$scope")
            }
        }
        return false
    }
}
