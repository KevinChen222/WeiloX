package com.amplayer.navidrome.automation.streaming

import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupManager
import com.amplayer.navidrome.backup.BackupPluginInstanceConfig
import com.amplayer.navidrome.backup.BackupServerEndpoint
import com.amplayer.navidrome.backup.BackupServerProfile
import com.amplayer.navidrome.core.model.ServerKind
import java.net.URI
import java.util.Locale
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Thrown if post-serialization verification detects any residual credential or secret key
 * prior to streaming a Backup v6 payload over ADB.
 */
class BackupRedactionViolationException(message: String) : SecurityException(message)

/**
 * Fail-closed, multi-layer credential stripper and post-serialization verifier for ADB Backup v6
 * streaming export.
 *
 * Guarantees that server passwords, API keys, self-hosted plugin credentials, cookies, tokens,
 * `userVariables` secrets, and `env.storage` secrets can never leave the device over ADB.
 */
object AdbBackupRedactionGuard {

    private val prettyJson: Json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val SAFE_EXACT_KEYS: Set<String> = setOf(
        "authmodename",
        "authmode",
        "apikeyauthenticationversion",
        "pinnedcertsha256",
        "localscriptsource",
        "localpackagebase64",
        "endpointlistjson",
        "endpointvariablekey",
        "nonsecretvariables",
    )

    private val STATIC_CODE_KEYS: Set<String> = setOf(
        "localscriptsource",
        "localpackagebase64",
    )

    private val FORBIDDEN_SECRET_KEY_SUBSTRINGS: List<String> = listOf(
        "credential",
        "password",
        "passwd",
        "apikey",
        "api_key",
        "cookie",
        "token",
        "secret",
        "bearer",
        "privatekey",
        "private_key",
        "uservariables",
        "env.storage",
        "envstorage",
        "sessionid",
        "session_id",
        "sessionkey",
        "session_key",
        "sabr",
        "authorization",
        "authheader",
        "auth_header",
    )

    private val SECRET_QUERY_PARAM_NAMES: Set<String> = setOf(
        "p",
        "t",
        "s",
        "password",
        "passwd",
        "pass",
        "apikey",
        "api_key",
        "token",
        "access_token",
        "refresh_token",
        "auth",
        "authorization",
        "cookie",
        "secret",
        "key",
        "session",
    )

    private val URL_WITH_USERINFO_REGEX = Regex("""https?://[^/\s@]+@""", RegexOption.IGNORE_CASE)
    private val BEARER_VALUE_REGEX = Regex("""(?i)\bbearer\s+[A-Za-z0-9._~+/=-]{8,}""")

    /**
     * Strips every plaintext credential from [payload] at the model layer, serializes to Backup v6
     * JSON, performs recursive JSON AST redaction, and asserts zero residual credential leakage.
     */
    fun encodeSanitizedAndVerify(payload: AmPlayerBackupPayload): String {
        val sanitizedModel = sanitizePayload(payload)
        val rawEncoded = BackupManager.encode(sanitizedModel)
        val parsed = prettyJson.parseToJsonElement(rawEncoded) as? JsonObject
            ?: throw BackupRedactionViolationException("Backup export root must be a JSON object")
        val redactedRoot = redactJsonObject(parsed)
        val finalJson = prettyJson.encodeToString(JsonObject.serializer(), redactedRoot)
        verifyZeroCredentialLeakage(finalJson)
        return finalJson
    }

    /**
     * Model-layer credential stripping:
     * - Drops legacy `SUBSONIC` entries (which require plaintext credentials for restore) so
     *   exported Backup v6 stays both zero-credential and `BackupManager.decode()`-compatible.
     * - Forces `credential = null` on every remaining [BackupServerProfile] and sanitizes URLs.
     * - Forces `selfHostedCredentials = emptyMap()` and strips secret keys from `nonSecretVariables`
     *   and `endpointListJson` on every [BackupPluginInstanceConfig].
     */
    fun sanitizePayload(payload: AmPlayerBackupPayload): AmPlayerBackupPayload {
        val cleanServers = payload.servers
            .filterNot { it.kindName.equals(ServerKind.SUBSONIC.name, ignoreCase = true) }
            .map(::sanitizeServerProfile)
        val normalizedServers = normalizeSingleActiveServer(cleanServers)
        val cleanPluginConfigs = payload.pluginInstanceConfigs.map(::sanitizePluginInstanceConfig)
        return payload.copy(
            schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
            servers = normalizedServers,
            pluginInstanceConfigs = cleanPluginConfigs,
        )
    }

    /**
     * Fail-closed post-serialization assertion that throws [BackupRedactionViolationException]
     * if any credential key, non-empty credential container, URL userinfo, or bearer header
     * remains anywhere in [jsonText].
     */
    fun verifyZeroCredentialLeakage(jsonText: String) {
        val root = runCatching { prettyJson.parseToJsonElement(jsonText) }.getOrNull() as? JsonObject
            ?: throw BackupRedactionViolationException("Exported backup is not a valid JSON object")
        assertElementClean(root, path = "$")
    }

    internal fun isForbiddenSecretKey(rawKey: String): Boolean {
        val normalized = rawKey.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return false
        if (normalized in SAFE_EXACT_KEYS) return false
        return FORBIDDEN_SECRET_KEY_SUBSTRINGS.any { forbidden -> forbidden in normalized }
    }

    internal fun sanitizeUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return trimmed
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            return trimmed
        }
        val parsed = runCatching { URI(trimmed) }.getOrNull()
        if (parsed == null) {
            return URL_WITH_USERINFO_REGEX.replace(trimmed) { match ->
                val scheme = match.value.substringBefore("://")
                "$scheme://"
            }
        }
        val cleanQuery = parsed.rawQuery?.let(::stripSecretQueryParams)
        return runCatching {
            URI(
                parsed.scheme,
                null,
                parsed.host,
                parsed.port,
                parsed.rawPath,
                cleanQuery,
                parsed.rawFragment,
            ).toASCIIString()
        }.getOrElse {
            URL_WITH_USERINFO_REGEX.replace(trimmed) { match ->
                val scheme = match.value.substringBefore("://")
                "$scheme://"
            }
        }
    }

    private fun sanitizeServerProfile(profile: BackupServerProfile): BackupServerProfile =
        profile.copy(
            primaryUrl = sanitizeUrl(profile.primaryUrl),
            fallbackUrl = profile.fallbackUrl?.let(::sanitizeUrl),
            fallbackUrls = profile.fallbackUrls.map(::sanitizeUrl),
            credential = null,
            endpoints = profile.endpoints.map(::sanitizeEndpoint),
        )

    private fun sanitizeEndpoint(endpoint: BackupServerEndpoint): BackupServerEndpoint =
        endpoint.copy(url = sanitizeUrl(endpoint.url))

    private fun normalizeSingleActiveServer(
        servers: List<BackupServerProfile>,
    ): List<BackupServerProfile> {
        if (servers.isEmpty()) return emptyList()
        val firstActive = servers.indexOfFirst { it.isActive }.takeIf { it >= 0 } ?: 0
        return servers.mapIndexed { idx, profile ->
            val shouldBeActive = idx == firstActive
            if (profile.isActive == shouldBeActive) profile else profile.copy(isActive = shouldBeActive)
        }
    }

    private fun sanitizePluginInstanceConfig(
        config: BackupPluginInstanceConfig,
    ): BackupPluginInstanceConfig {
        val safeNonSecret = LinkedHashMap<String, String>()
        for ((rawKey, rawValue) in config.nonSecretVariables) {
            val key = rawKey.trim()
            if (key.isEmpty() || isForbiddenSecretKey(key)) continue
            val cleanVal = sanitizeStringValue(rawValue.trim())
            if (cleanVal.isNotEmpty()) {
                safeNonSecret[key] = cleanVal
            }
        }
        val cleanEndpointJson = config.endpointListJson?.let(::redactNestedJsonStringIfPossible)
        return config.copy(
            endpointListJson = cleanEndpointJson,
            nonSecretVariables = safeNonSecret,
            selfHostedCredentials = emptyMap(),
        )
    }

    private fun redactJsonObject(obj: JsonObject): JsonObject {
        val out = LinkedHashMap<String, JsonElement>(obj.size)
        for ((key, value) in obj) {
            val lower = key.trim().lowercase(Locale.ROOT)
            when {
                lower == "credential" -> {
                    // Omit plaintext credential completely (BackupServerProfile.credential defaults to null).
                    continue
                }
                lower == "selfhostedcredentials" -> {
                    out[key] = JsonObject(emptyMap())
                }
                isForbiddenSecretKey(key) -> {
                    continue
                }
                lower in STATIC_CODE_KEYS -> {
                    out[key] = value
                }
                lower == "endpointlistjson" && value is JsonPrimitive && value.isString -> {
                    out[key] = JsonPrimitive(redactNestedJsonStringIfPossible(value.content))
                }
                else -> {
                    out[key] = redactJsonElement(value)
                }
            }
        }
        return JsonObject(out)
    }

    private fun redactJsonElement(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> redactJsonObject(element)
        is JsonArray -> JsonArray(element.map(::redactJsonElement))
        is JsonPrimitive -> if (element.isString) {
            JsonPrimitive(sanitizeStringValue(element.content))
        } else {
            element
        }
    }

    private fun redactNestedJsonStringIfPossible(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
            return sanitizeStringValue(raw)
        }
        val nested = runCatching { prettyJson.parseToJsonElement(trimmed) }.getOrNull()
            ?: return sanitizeStringValue(raw)
        val redacted = redactJsonElement(nested)
        return Json.encodeToString(JsonElement.serializer(), redacted)
    }

    private fun sanitizeStringValue(value: String): String {
        if (value.startsWith("http://", ignoreCase = true) || value.startsWith("https://", ignoreCase = true)) {
            return sanitizeUrl(value)
        }
        if (BEARER_VALUE_REGEX.containsMatchIn(value)) {
            return ""
        }
        return value
    }

    private fun stripSecretQueryParams(rawQuery: String): String? {
        if (rawQuery.isEmpty()) return null
        val kept = rawQuery.split('&').filter { pair ->
            val key = pair.substringBefore('=').trim().lowercase(Locale.ROOT)
            key.isNotEmpty() && key !in SECRET_QUERY_PARAM_NAMES
        }
        return kept.takeIf { it.isNotEmpty() }?.joinToString("&")
    }

    private fun assertElementClean(element: JsonElement, path: String) {
        when (element) {
            is JsonObject -> {
                for ((key, value) in element) {
                    val lower = key.trim().lowercase(Locale.ROOT)
                    val childPath = "$path.$key"
                    if (lower == "credential") {
                        if (value !is JsonNull && !(value is JsonPrimitive && value.isString && value.content.isBlank())) {
                            throw BackupRedactionViolationException("Residual non-null credential at $childPath")
                        }
                        continue
                    }
                    if (lower == "selfhostedcredentials") {
                        if (value !is JsonObject || value.isNotEmpty()) {
                            throw BackupRedactionViolationException("Residual selfHostedCredentials at $childPath")
                        }
                        continue
                    }
                    if (isForbiddenSecretKey(key)) {
                        throw BackupRedactionViolationException("Forbidden secret key '$key' at $childPath")
                    }
                    if (lower in STATIC_CODE_KEYS) {
                        continue
                    }
                    if (lower == "endpointlistjson" && value is JsonPrimitive && value.isString) {
                        val nested = runCatching { prettyJson.parseToJsonElement(value.content) }.getOrNull()
                        if (nested != null) {
                            assertElementClean(nested, "$childPath(json)")
                        }
                        continue
                    }
                    assertElementClean(value, childPath)
                }
            }
            is JsonArray -> {
                element.forEachIndexed { idx, item ->
                    assertElementClean(item, "$path[$idx]")
                }
            }
            is JsonPrimitive -> {
                if (!element.isString) return
                val text = element.content
                if (URL_WITH_USERINFO_REGEX.containsMatchIn(text)) {
                    throw BackupRedactionViolationException("Residual URL userinfo credential at $path")
                }
                if (BEARER_VALUE_REGEX.containsMatchIn(text)) {
                    throw BackupRedactionViolationException("Residual Bearer token at $path")
                }
                if (hasSecretQueryParam(text)) {
                    throw BackupRedactionViolationException("Residual secret URL query parameter at $path")
                }
            }
        }
    }

    private fun hasSecretQueryParam(text: String): Boolean {
        if (!text.startsWith("http://", ignoreCase = true) && !text.startsWith("https://", ignoreCase = true)) {
            return false
        }
        val query = runCatching { URI(text).rawQuery }.getOrNull() ?: return false
        return query.split('&').any { pair ->
            pair.substringBefore('=').trim().lowercase(Locale.ROOT) in SECRET_QUERY_PARAM_NAMES
        }
    }
}
