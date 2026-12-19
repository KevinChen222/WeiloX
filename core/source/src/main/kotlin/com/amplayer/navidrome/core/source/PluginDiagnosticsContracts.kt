package com.amplayer.navidrome.core.source

import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * Severity level for plugin runtime diagnostic log entries.
 */
@Serializable
enum class PluginLogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

/**
 * Functional subsystem category for plugin runtime diagnostic log entries.
 */
@Serializable
enum class PluginLogCategory {
    LIFECYCLE,
    SANDBOX,
    JS_CONSOLE,
    HTTP,
    AUTH,
    STREAM,
    DRM,
    PLAYBACK,
    STORAGE,
}

/**
 * Single privacy-redacted diagnostic event emitted by plugin runtime or playback hooks.
 */
@Serializable
data class PluginDiagnosticLogEntry(
    val timestampEpochMs: Long,
    val level: PluginLogLevel,
    val category: PluginLogCategory,
    val pluginId: String? = null,
    val event: String,
    val message: String,
    val detail: String? = null,
)

/**
 * Pure-JVM diagnostic log sink shared across `:core:plugin-runtime`, `:core:playback`, and `:app`.
 */
interface PluginDiagnosticLogger {
    fun log(
        level: PluginLogLevel,
        category: PluginLogCategory,
        pluginId: String?,
        event: String,
        message: String,
        detail: String? = null,
    )

    fun snapshot(
        pluginId: String? = null,
        limit: Int = DEFAULT_SNAPSHOT_LIMIT,
    ): List<PluginDiagnosticLogEntry>

    fun entryCount(pluginId: String? = null): Int

    fun clear(pluginId: String? = null)

    /**
     * Retains the latest structured DRM or playback failure summary independently of the rolling
     * log ring buffer so subsequent browsing/network traffic cannot evict root-cause details.
     */
    fun recordFailureSummary(summary: PluginDiagnosticFailureSummary) = Unit

    /**
     * Returns the latest retained [PluginDiagnosticFailureSummary] matching [pluginId] (or across
     * all scopes when [pluginId] is `null`), or `null` if none recorded.
     */
    fun latestFailureSummary(pluginId: String? = null): PluginDiagnosticFailureSummary? = null

    companion object {
        const val DEFAULT_SNAPSHOT_LIMIT: Int = 1_000
        const val DEFAULT_EXPORT_SNAPSHOT_LIMIT: Int = 1_500
    }
}

/**
 * No-op [PluginDiagnosticLogger] used as a zero-overhead default in tests and standalone setups.
 */
object NoOpPluginDiagnosticLogger : PluginDiagnosticLogger {
    override fun log(
        level: PluginLogLevel,
        category: PluginLogCategory,
        pluginId: String?,
        event: String,
        message: String,
        detail: String?,
    ) = Unit

    override fun snapshot(pluginId: String?, limit: Int): List<PluginDiagnosticLogEntry> = emptyList()

    override fun entryCount(pluginId: String?): Int = 0

    override fun clear(pluginId: String?) = Unit
}

/**
 * Pure-JVM privacy redactor ensuring exported diagnostic logs never leak credentials, cookies,
 * bearer tokens, JWTs, API keys, passwords, or Apple Music user tokens.
 */
object PluginDiagnosticRedactor {

    private val SENSITIVE_HEADER_NAMES: Set<String> = setOf(
        "authorization",
        "proxy-authorization",
        "cookie",
        "set-cookie",
        "media-user-token",
        "music-user-token",
        "x-apple-music-user-token",
        "x-media-user-token",
        "x-music-user-token",
        "x-api-key",
        "api-key",
        "apikey",
        "x-token",
        "x-auth-token",
        "x-access-token",
        "x-refresh-token",
        "x-csrf-token",
        "x-xsrf-token",
        "x-session-token",
        "x-dev-token",
        "x-developer-token",
        "x-secret",
        "x-signature",
        "x-weilox-internal-server-id",
        "x-visitor-id",
        "x-authuser",
        "x-pageid",
    )

    private val SENSITIVE_HEADER_KEYWORDS: List<String> = listOf(
        "token",
        "cookie",
        "auth",
        "secret",
        "password",
        "passwd",
        "apikey",
        "api-key",
        "session",
        "signature",
        "credential",
        "visitor-id",
        "visitor_id",
        "authuser",
        "pageid",
        "potoken",
        "po-token",
        "po_token",
        "ustreamer",
        "sapisid",
        "reload-token",
    )

    private val SENSITIVE_QUERY_KEYS: Set<String> = setOf(
        "token",
        "key",
        "auth",
        "sig",
        "sign",
        "signature",
        "password",
        "passwd",
        "pwd",
        "secret",
        "cookie",
        "mut",
        "access_token",
        "refresh_token",
        "id_token",
        "session",
        "session_id",
        "sessionid",
        "apikey",
        "api_key",
        "dev_token",
        "developer_token",
        "media-user-token",
        "music-user-token",
        "media_user_token",
        "music_user_token",
        "signedrequest",
        "x-amz-signature",
        "x-amz-credential",
        "x-amz-security-token",
        "auth_key",
        "credential",
        "credentials",
        "jwt",
        "bearer",
        "pot",
        "po_token",
        "potoken",
        "lsig",
        "sabr_token",
        "reload_token",
        "reload_context",
        "ustreamer",
        "ustreamer_config",
        "playback_cookie",
        "visitor_data",
        "sapisidhash",
        "sapisid",
        "psid",
        "ei",
        "ip",
        "device_unique_id",
        "provisioning_id",
        "key_request",
        "license_response",
    )

    private val SENSITIVE_QUERY_KEYWORDS: List<String> = listOf(
        "token",
        "secret",
        "password",
        "passwd",
        "cookie",
        "signature",
        "apikey",
        "api_key",
        "auth",
        "session",
        "credential",
        "potoken",
        "ustreamer",
        "reload_context",
        "visitor_data",
        "sapisid",
    )

    private val SENSITIVE_PATH_KEYS: Set<String> = setOf(
        "ip",
        "sig",
        "lsig",
        "s",
        "n",
        "pot",
        "ei",
        "token",
        "signature",
        "key",
        "secret",
        "auth",
        "cookie",
        "session",
    )

    private val COOKIE_METADATA_ATTRIBUTES: Set<String> = setOf(
        "path",
        "domain",
        "expires",
        "max-age",
        "samesite",
        "priority",
        "partitioned",
        "secure",
        "httponly",
    )

    private val URL_REGEX = Regex("""https?://[^\s"'<>)\]]+""", RegexOption.IGNORE_CASE)
    private val BEARER_OR_BASIC_REGEX = Regex(
        """\b(Bearer|Basic)\s+([A-Za-z0-9._~+/=-]{4,})""",
        RegexOption.IGNORE_CASE,
    )
    private val JWT_REGEX = Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b""")
    private val COOKIE_HEADER_LINE_REGEX = Regex(
        """(?i)\b(set-cookie|cookie)\s*[:=]\s*([^\r\n;]+(?:;\s*[^\r\n;]+)*)""",
    )
    private val SENSITIVE_JSON_FIELD_REGEX = Regex(
        """(?i)"(authorization|proxy-authorization|cookie|set-cookie|media-user-token|music-user-token|x-apple-music-user-token|media_user_token|music_user_token|x-api-key|api-key|apikey|api_key|x-token|x-auth-token|access_token|refresh_token|dev_token|developer_token|password|passwd|secret|signature|session_token|csrf_token|x-csrf-token|token|videoPlaybackUstreamerConfigBase64|videoPlaybackUstreamerConfig|ustreamerConfig|poTokenBase64|poToken|po_token|playbackCookieBase64|playbackCookie|playback_cookie|initialPlaybackCookieBase64|reloadContextBase64|reloadContext|reloadToken|sabrContextUpdate|sabrContexts|sabrContext|serviceIntegrityDimensions|serverAbrStreamingUrl|visitorData|visitor_data|sapisid|sapisidhash|authuser|deviceUniqueId|device_unique_id|provisioningId|provisioning_id|keyRequestBase64|keyRequest|key_request|licenseResponse|licenseBase64|signedRequest|drmSessionId|drm_session_id|rawSessionId)"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""",
    )
    private val SENSITIVE_KV_FIELD_REGEX = Regex(
        """(?i)\b(authorization|proxy-authorization|media-user-token|music-user-token|x-apple-music-user-token|media_user_token|music_user_token|x-api-key|api-key|apikey|api_key|x-token|x-auth-token|access_token|refresh_token|dev_token|developer_token|password|passwd|secret|x-csrf-token|videoPlaybackUstreamerConfigBase64|videoPlaybackUstreamerConfig|ustreamerConfig|poTokenBase64|poToken|po_token|playbackCookieBase64|playbackCookie|playback_cookie|initialPlaybackCookieBase64|reloadContextBase64|reloadContext|reloadToken|sabrContextUpdate|sabrContexts|sabrContext|serviceIntegrityDimensions|serverAbrStreamingUrl|visitorData|visitor_data|sapisid|sapisidhash|authuser|deviceUniqueId|device_unique_id|provisioningId|provisioning_id|keyRequestBase64|keyRequest|key_request|licenseResponse|licenseBase64|signedRequest|drmSessionId|drm_session_id|rawSessionId)\s*[:=]\s*([^\s,;"'&}\]]+)""",
    )

    fun isSensitiveHeader(name: String): Boolean {
        val normalized = name.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return false
        if (normalized in SENSITIVE_HEADER_NAMES) return true
        return SENSITIVE_HEADER_KEYWORDS.any { keyword -> normalized.contains(keyword) }
    }

    fun isSensitiveQueryKey(key: String): Boolean {
        val normalized = key.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return false
        if (normalized in SENSITIVE_QUERY_KEYS) return true
        return SENSITIVE_QUERY_KEYWORDS.any { keyword -> normalized.contains(keyword) }
    }

    fun redactedPlaceholder(length: Int): String = "[REDACTED len=${length.coerceAtLeast(0)}]"

    fun redactHeaderValue(name: String, value: String): String {
        val normalized = name.trim().lowercase(Locale.ROOT)
        if (normalized == "cookie" || normalized == "set-cookie") {
            return redactedPlaceholder(value.length)
        }
        return if (isSensitiveHeader(normalized)) {
            redactedPlaceholder(value.length)
        } else {
            redactText(value)
        }
    }

    fun redactHeaders(headers: Map<String, String>): Map<String, String> {
        if (headers.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>(headers.size)
        for ((k, v) in headers) {
            out[k] = redactHeaderValue(k, v)
        }
        return out
    }

    /**
     * Redacts cookie values inside a `Cookie` or `Set-Cookie` string (`name=value; ...`) while
     * keeping cookie names and standard attributes (`Path`, `Domain`, `SameSite`, etc.) readable.
     */
    fun redactCookiePairs(rawCookie: String): String {
        if (rawCookie.isBlank()) return rawCookie
        return rawCookie.split(';').joinToString("; ") { segment ->
            val trimmed = segment.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) {
                trimmed
            } else {
                val key = trimmed.substring(0, eqIdx).trim()
                val value = trimmed.substring(eqIdx + 1).trim()
                if (key.lowercase(Locale.ROOT) in COOKIE_METADATA_ATTRIBUTES) {
                    "$key=$value"
                } else if (value.startsWith("[REDACTED")) {
                    "$key=$value"
                } else {
                    "$key=${redactedPlaceholder(value.length)}"
                }
            }
        }
    }

    /**
     * Keeps `scheme://host[:port]/path` and non-sensitive query parameters readable while redacting
     * userinfo and any sensitive query values (or embedded JWTs/Bearer tokens).
     */
    fun redactUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return trimmed

        val parsed = runCatching { URI(trimmed) }.getOrNull()
        if (parsed != null && !parsed.scheme.isNullOrBlank() && !parsed.rawAuthority.isNullOrBlank()) {
            val authority = parsed.rawAuthority
            val safeAuthority = if ('@' in authority) {
                val hostPart = authority.substringAfterLast('@')
                "[REDACTED]@$hostPart"
            } else {
                authority
            }
            val safePath = redactPathTokens(parsed.rawPath.orEmpty())
            val safeQuery = parsed.rawQuery?.let(::redactQueryString)
            val safeFragment = parsed.rawFragment?.takeIf { it.isNotEmpty() }?.let { frag ->
                if ('=' in frag) redactQueryString(frag) else redactInlineTokens(frag)
            }
            return buildString {
                append(parsed.scheme)
                append("://")
                append(safeAuthority)
                append(safePath)
                if (safeQuery != null) {
                    append('?')
                    append(safeQuery)
                }
                if (safeFragment != null) {
                    append('#')
                    append(safeFragment)
                }
            }
        }

        // Fallback for non-RFC-strict URLs with spaces or unencoded characters.
        val hashIdx = trimmed.indexOf('#')
        val withoutFragment = if (hashIdx >= 0) trimmed.substring(0, hashIdx) else trimmed
        val fragment = if (hashIdx >= 0) trimmed.substring(hashIdx + 1) else null
        val qIdx = withoutFragment.indexOf('?')
        val base = if (qIdx >= 0) withoutFragment.substring(0, qIdx) else withoutFragment
        val query = if (qIdx >= 0) withoutFragment.substring(qIdx + 1) else null
        val safeBase = redactPathInBaseUrl(redactUserInfoInBaseUrl(base))
        return buildString {
            append(safeBase)
            if (query != null) {
                append('?')
                append(redactQueryString(query))
            }
            if (fragment != null) {
                append('#')
                append(if ('=' in fragment) redactQueryString(fragment) else redactInlineTokens(fragment))
            }
        }
    }

    /**
     * Returns only `scheme://host[:port]/path` (query/fragment/userinfo omitted) for compact logs.
     */
    fun redactUrlHostAndPath(rawUrl: String): String {
        val redacted = redactUrl(rawUrl)
        return redacted.substringBefore('?').substringBefore('#')
    }

    /**
     * Redacts URLs, Bearer/Basic tokens, JWTs, Cookie strings, and inline secret header/JSON fields.
     */
    fun redactText(input: String): String {
        if (input.isEmpty()) return input
        var out = URL_REGEX.replace(input) { match ->
            redactUrl(match.value)
        }
        out = SENSITIVE_JSON_FIELD_REGEX.replace(out) { match ->
            val key = match.groupValues[1]
            val value = match.groupValues[2]
            if (value.startsWith("[REDACTED")) {
                match.value
            } else {
                """"$key":"${redactedPlaceholder(value.length)}""""
            }
        }
        out = COOKIE_HEADER_LINE_REGEX.replace(out) { match ->
            val headerName = match.groupValues[1]
            val cookieBody = match.groupValues[2]
            if (cookieBody.trim().startsWith("[REDACTED")) {
                match.value
            } else if ('=' in cookieBody) {
                "$headerName: ${redactCookiePairs(cookieBody)}"
            } else {
                "$headerName: ${redactedPlaceholder(cookieBody.trim().length)}"
            }
        }
        out = redactInlineTokens(out)
        out = SENSITIVE_KV_FIELD_REGEX.replace(out) { match ->
            val key = match.groupValues[1]
            val value = match.groupValues[2]
            val separator = if (':' in match.value.substring(key.length, match.value.length - value.length)) ": " else "="
            if (value.startsWith("[REDACTED")) {
                match.value
            } else {
                "$key$separator${redactedPlaceholder(value.length)}"
            }
        }
        return out
    }

    private fun redactInlineTokens(text: String): String {
        var out = BEARER_OR_BASIC_REGEX.replace(text) { match ->
            val scheme = match.groupValues[1]
            val token = match.groupValues[2]
            if (token.startsWith("[REDACTED")) {
                match.value
            } else {
                "$scheme ${redactedPlaceholder(token.length)}"
            }
        }
        out = JWT_REGEX.replace(out) { match ->
            "[REDACTED_JWT len=${match.value.length}]"
        }
        return out
    }

    private fun redactQueryString(rawQuery: String): String {
        if (rawQuery.isEmpty()) return rawQuery
        return rawQuery.split('&').joinToString("&") { part ->
            val eqIdx = part.indexOf('=')
            if (eqIdx < 0) {
                if (isSensitiveQueryKey(part)) "$part=[REDACTED]" else redactInlineTokens(part)
            } else {
                val key = part.substring(0, eqIdx)
                val value = part.substring(eqIdx + 1)
                if (isSensitiveQueryKey(key)) {
                    if (value.startsWith("[REDACTED")) "$key=$value" else "$key=${redactedPlaceholder(value.length)}"
                } else {
                    "$key=${redactInlineTokens(value)}"
                }
            }
        }
    }

    private fun redactPathTokens(path: String): String {
        if (path.isEmpty()) return path
        val segments = path.split('/')
        val out = ArrayList<String>(segments.size)
        var i = 0
        while (i < segments.size) {
            val segment = segments[i]
            val lower = segment.lowercase(Locale.ROOT)
            if (lower in SENSITIVE_PATH_KEYS && i + 1 < segments.size && segments[i + 1].isNotEmpty()) {
                out.add(segment)
                val value = segments[i + 1]
                out.add(if (value.startsWith("[REDACTED")) value else redactedPlaceholder(value.length))
                i += 2
            } else {
                out.add(JWT_REGEX.replace(segment) { m -> "[REDACTED_JWT len=${m.value.length}]" })
                i += 1
            }
        }
        return out.joinToString("/")
    }

    private fun redactPathInBaseUrl(base: String): String {
        val schemeIdx = base.indexOf("://")
        if (schemeIdx < 0) return redactPathTokens(base)
        val pathStart = base.indexOf('/', schemeIdx + 3)
        if (pathStart < 0) return base
        return base.substring(0, pathStart) + redactPathTokens(base.substring(pathStart))
    }

    private fun redactUserInfoInBaseUrl(base: String): String {
        val schemeIdx = base.indexOf("://")
        if (schemeIdx < 0) return base
        val authStart = schemeIdx + 3
        val pathStart = base.indexOf('/', authStart).let { if (it < 0) base.length else it }
        val authority = base.substring(authStart, pathStart)
        if ('@' !in authority) return base
        val hostPart = authority.substringAfterLast('@')
        return base.substring(0, authStart) + "[REDACTED]@$hostPart" + base.substring(pathStart)
    }
}

/**
 * Non-secret host device and audio/DRM capability metadata included at the top of diagnostic logs.
 */
data class PluginDiagnosticDeviceInfo(
    val appVersion: String,
    val androidVersion: String,
    val androidSdkInt: Int,
    val deviceManufacturer: String,
    val deviceModel: String,
    val supportedAbis: List<String> = emptyList(),
    val localeTag: String = "",
    val audioCapabilities: DeviceAudioCapabilities = DeviceAudioCapabilities(),
)

/**
 * Secret-free metadata snapshot for an installed plugin included in diagnostic reports.
 * [userVariablePresence] stores ONLY variable key names and whether each has a non-empty value.
 */
data class PluginDiagnosticPluginSummary(
    val pluginId: String,
    val name: String,
    val version: String? = null,
    val kind: PluginKind = PluginKind.PRIMARY,
    val enabled: Boolean = true,
    val packageFormat: PluginPackageFormat = PluginPackageFormat.SINGLE_JS,
    val packageFileCount: Int = 1,
    val minHostVersion: String? = null,
    val declaredDomains: List<String> = emptyList(),
    val networkPolicyAllowedHosts: List<String> = emptyList(),
    val allowPrivateNetwork: Boolean = false,
    val loggedIn: Boolean = false,
    val accountNickname: String? = null,
    val attachedEnhancerId: String? = null,
    val userVariablePresence: Map<String, Boolean> = emptyMap(),
) {
    companion object {
        fun fromInstalledPlugin(
            plugin: InstalledPlugin,
            userVariables: Map<String, String> = emptyMap(),
        ): PluginDiagnosticPluginSummary {
            val allKeys = LinkedHashSet<String>()
            plugin.authSpec.userVariables.forEach { spec ->
                spec.key.trim().takeIf { it.isNotEmpty() }?.let(allKeys::add)
            }
            userVariables.keys.forEach { key ->
                key.trim().takeIf { it.isNotEmpty() }?.let(allKeys::add)
            }
            val presence = LinkedHashMap<String, Boolean>(allKeys.size)
            for (key in allKeys.sorted()) {
                presence[key] = !userVariables[key].isNullOrBlank()
            }
            return PluginDiagnosticPluginSummary(
                pluginId = plugin.pluginId,
                name = plugin.name,
                version = plugin.version,
                kind = plugin.kind,
                enabled = plugin.enabled,
                packageFormat = plugin.packageFormat,
                packageFileCount = plugin.packageFileCount,
                minHostVersion = plugin.minHostVersion,
                declaredDomains = plugin.declaredDomains.toList(),
                networkPolicyAllowedHosts = plugin.networkPolicy.allowedHosts.toList(),
                allowPrivateNetwork = plugin.networkPolicy.allowPrivateNetwork,
                loggedIn = plugin.authState.loggedIn,
                accountNickname = plugin.authState.account?.nickname?.takeIf { it.isNotBlank() },
                attachedEnhancerId = plugin.attachedEnhancerId,
                userVariablePresence = presence,
            )
        }
    }
}

/**
 * Pure-JVM formatter producing human-readable `.log` diagnostic reports with defense-in-depth
 * secret redaction across headers, plugin metadata, and runtime log timelines.
 */
object PluginDiagnosticReportFormatter {

    const val DEFAULT_MAX_TIMELINE_BYTES: Int = PluginDiagnosticFailureFormatter.DEFAULT_MAX_TIMELINE_BYTES

    private val UTC_FORMATTER: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT
    private val LOCAL_FORMATTER: DateTimeFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

    fun formatReport(
        deviceInfo: PluginDiagnosticDeviceInfo,
        plugins: List<PluginDiagnosticPluginSummary>,
        entries: List<PluginDiagnosticLogEntry>,
        targetPluginId: String? = null,
        exportedAtEpochMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        latestFailure: PluginDiagnosticFailureSummary? = null,
        totalRecordedEntries: Int? = null,
        maxTimelineBytes: Int = DEFAULT_MAX_TIMELINE_BYTES,
    ): String {
        val instant = Instant.ofEpochMilli(exportedAtEpochMs)
        val utcStamp = UTC_FORMATTER.format(instant)
        val localStamp = LOCAL_FORMATTER.format(instant.atZone(zoneId))
        val normalizedTarget = targetPluginId?.trim()?.takeIf { it.isNotEmpty() }
        val filteredEntries = if (normalizedTarget != null) {
            entries.filter { it.pluginId == normalizedTarget }
        } else {
            entries
        }
        val caps = deviceInfo.audioCapabilities
        val mimes = caps.supportedMimeTypes
        val supportsFlac = "audio/flac" in mimes
        val supportsAc4 = "audio/ac4" in mimes

        return buildString(capacity = 4096) {
            appendLine("=== WeiloX Plugin Runtime Diagnostic Report ===")
            appendLine("ExportedAtUTC: $utcStamp")
            appendLine("ExportedAtLocal: $localStamp")
            appendLine("Scope: ${normalizedTarget?.let { "plugin:$it" } ?: "ALL_PLUGINS"}")
            appendLine("PrivacyNote: Credentials, cookies, authorization headers, JWTs, tokens, and secret query values are automatically redacted.")
            appendLine()

            appendLine("[Host & Device]")
            appendLine("WeiloXVersion: ${deviceInfo.appVersion}")
            appendLine("Android: ${deviceInfo.androidVersion} (SDK ${deviceInfo.androidSdkInt})")
            appendLine("Device: ${deviceInfo.deviceManufacturer} ${deviceInfo.deviceModel}")
            appendLine("ABIs: ${deviceInfo.supportedAbis.ifEmpty { listOf("unknown") }.joinToString(", ")}")
            if (deviceInfo.localeTag.isNotBlank()) {
                appendLine("Locale: ${deviceInfo.localeTag}")
            }
            appendLine()

            appendLine("[Device Audio & DRM Capabilities]")
            appendLine("DrmSchemes: ${caps.drmSchemes.ifEmpty { listOf("none") }.joinToString(", ")}")
            if (caps.supportedSabrVersion != null) {
                val sabrContainers = caps.sabrAudioContainers.ifEmpty { listOf("none") }.joinToString(", ")
                appendLine("SabrSupport: v${caps.supportedSabrVersion} (containers=$sabrContainers)")
            }
            appendLine(
                "CodecFlags: dolbyAtmos=${caps.supportsDolbyAtmos}, eac3=${caps.supportsEac3}, " +
                    "ac3=${caps.supportsAc3}, ac4=$supportsAc4, alac=${caps.supportsAlac}, flac=$supportsFlac",
            )
            appendLine(
                "SupportedAudioMimeTypes (${mimes.size}): ${mimes.ifEmpty { listOf("none") }.joinToString(", ")}",
            )
            appendLine()

            val orderedPlugins = if (normalizedTarget != null) {
                plugins.sortedByDescending { it.pluginId == normalizedTarget }
            } else {
                plugins
            }
            appendLine("[Installed Plugins (${orderedPlugins.size})]")
            if (orderedPlugins.isEmpty()) {
                appendLine("(none)")
            } else {
                for (plugin in orderedPlugins) {
                    val targetMarker = if (normalizedTarget != null && plugin.pluginId == normalizedTarget) " *TARGET*" else ""
                    appendLine(
                        "- ${plugin.pluginId}$targetMarker | name=${sanitizeSingleLine(plugin.name)} " +
                            "| version=${plugin.version ?: "unknown"} | kind=${plugin.kind.name} " +
                            "| enabled=${plugin.enabled} | format=${plugin.packageFormat.name}(${plugin.packageFileCount})",
                    )
                    if (!plugin.minHostVersion.isNullOrBlank()) {
                        appendLine("    minHostVersion=${plugin.minHostVersion}")
                    }
                    if (plugin.declaredDomains.isNotEmpty()) {
                        appendLine("    declaredDomains=${plugin.declaredDomains.joinToString(", ")}")
                    }
                    val policyHosts = if (plugin.networkPolicyAllowedHosts.isEmpty()) {
                        "unrestricted"
                    } else {
                        plugin.networkPolicyAllowedHosts.joinToString(", ")
                    }
                    appendLine("    networkPolicy: allowedHosts=[$policyHosts], allowPrivateNetwork=${plugin.allowPrivateNetwork}")
                    val safeNick = plugin.accountNickname?.let { sanitizeSingleLine(PluginDiagnosticRedactor.redactText(it)) }
                    appendLine(
                        "    authState: loggedIn=${plugin.loggedIn}" +
                            (if (safeNick != null) ", account=$safeNick" else ""),
                    )
                    if (!plugin.attachedEnhancerId.isNullOrBlank()) {
                        appendLine("    attachedEnhancerId=${plugin.attachedEnhancerId}")
                    }
                    if (plugin.userVariablePresence.isNotEmpty()) {
                        val varsSummary = plugin.userVariablePresence.entries.joinToString(", ") { (k, isSet) ->
                            "$k=${if (isSet) "SET" else "EMPTY"}"
                        }
                        appendLine("    userVariables (keys only): $varsSummary")
                    }
                }
            }
            appendLine()

            val scopedFailure = latestFailure?.takeIf { failure ->
                normalizedTarget == null || failure.pluginId == normalizedTarget
            }
            if (scopedFailure != null) {
                PluginDiagnosticFailureFormatter.appendLatestFailureSection(this, scopedFailure)
            }

            PluginDiagnosticFailureFormatter.appendTimelineSection(
                out = this,
                filteredEntries = filteredEntries,
                latestFailure = scopedFailure,
                totalRecordedEntries = totalRecordedEntries,
                maxTimelineBytes = maxTimelineBytes,
            )
        }
    }

    private fun sanitizeSingleLine(raw: String): String =
        raw.replace('\r', ' ').replace('\n', ' ').trim()
}
