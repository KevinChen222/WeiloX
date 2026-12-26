package com.amplayer.navidrome.core.pluginruntime.pkg

import com.amplayer.navidrome.core.source.PluginEndpointListSpec
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginQrAuthSpec
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.core.source.PluginVariableOption
import com.amplayer.navidrome.core.source.PluginVariableType
import com.amplayer.navidrome.core.source.PluginWebAuthSpec
import com.amplayer.navidrome.core.source.ScrobbleSubmissionTiming
import java.util.Locale
import kotlinx.collections.immutable.toImmutableList
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class ManifestNetworkPolicy(
    val allowedHosts: List<String> = emptyList(),
    val allowPrivateNetwork: Boolean = false,
    val deriveHostsFromEndpointVariables: Boolean = false,
) {
    fun toDomain(): PluginNetworkPolicy = PluginNetworkPolicy(
        allowedHosts = allowedHosts,
        allowPrivateNetwork = allowPrivateNetwork,
        deriveHostsFromEndpointVariables = deriveHostsFromEndpointVariables,
    ).normalized()
}

@Serializable
data class ManifestRequestPolicy(
    val maxConcurrentRequests: Int? = null,
    val minRequestIntervalMs: Long? = null,
    val respectRetryAfter: Boolean? = null,
    val allowPreload: Boolean? = null,
    val allowDownload: Boolean? = null,
    val maxPlaylistBatchSize: Int? = null,
) {
    fun toDomain(): PluginRequestPolicy = PluginRequestPolicy.createClamped(
        maxConcurrentRequests = maxConcurrentRequests,
        minRequestIntervalMs = minRequestIntervalMs,
        respectRetryAfter = respectRetryAfter,
        allowPreload = allowPreload,
        allowDownload = allowDownload,
        maxPlaylistBatchSize = maxPlaylistBatchSize,
    )
}

@Serializable
data class ManifestScrobblePolicy(
    val supportsNowPlaying: Boolean? = null,
    val submissionTiming: String? = null,
    val maxBatchSize: Int? = null,
    val minListenSeconds: Int? = null,
    val minListenRatio: Double? = null,
    val supportsPodcastProgress: Boolean? = null,
    val podcastProgressIntervalSec: Int? = null,
    val requiresAuth: Boolean? = null,
) {
    fun validateErrors(): List<String> = PluginScrobblePolicy.validateRaw(
        submissionTimingRaw = submissionTiming,
        maxBatchSize = maxBatchSize,
        minListenSeconds = minListenSeconds,
        minListenRatio = minListenRatio,
        podcastProgressIntervalSec = podcastProgressIntervalSec,
    )

    fun toDomain(): PluginScrobblePolicy = PluginScrobblePolicy.createClamped(
        supportsNowPlaying = supportsNowPlaying,
        submissionTiming = submissionTiming?.let(ScrobbleSubmissionTiming::fromWireKey),
        maxBatchSize = maxBatchSize,
        minListenSeconds = minListenSeconds,
        minListenRatio = minListenRatio,
        supportsPodcastProgress = supportsPodcastProgress,
        podcastProgressIntervalSec = podcastProgressIntervalSec,
        requiresAuth = requiresAuth,
    )
}

@Serializable
data class ManifestRequestHeaderRule(
    val hosts: List<String> = emptyList(),
    val kinds: List<String> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
) {
    fun toDomain(): PluginRequestHeaderRule = PluginRequestHeaderRule(
        hosts = hosts,
        kinds = kinds.mapNotNull { PluginRequestHeaderKind.fromWireKey(it) }.toSet(),
        headers = headers,
    )
}

@Serializable
data class ManifestUserVariable(
    val key: String,
    val name: String? = null,
    val hint: String? = null,
    val secret: Boolean = false,
    val type: String? = null,
    val options: List<JsonElement> = emptyList(),
    val helpUrl: String? = null,
    val link: String? = null,
    val endpointListSpec: PluginEndpointListSpec? = null,
) {
    fun toDomain(translate: (String?) -> String?): PluginUserVariableSpec? {
        val cleanKey = key.trim()
        if (cleanKey.isEmpty()) return null
        val rawName = name?.trim()?.takeIf { it.isNotEmpty() } ?: cleanKey
        val translatedName = translate(rawName)?.takeIf { it.isNotBlank() } ?: rawName
        val translatedHint = translate(hint)?.takeIf { it.isNotBlank() }
        val parsedType = PluginVariableType.fromWireKey(type)
        val effectiveSecret = secret || parsedType == PluginVariableType.PASSWORD
        val resolvedType = when {
            effectiveSecret -> PluginVariableType.PASSWORD
            parsedType != null -> parsedType
            else -> PluginVariableType.TEXT
        }
        val parsedOptions = options.mapNotNull { elem ->
            when (elem) {
                is JsonPrimitive -> {
                    val v = elem.contentOrNull?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    val label = translate(v)?.takeIf { it.isNotBlank() } ?: v
                    PluginVariableOption(value = v, label = label)
                }
                is JsonObject -> {
                    val v = elem["value"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val rawLabel = elem["label"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                        ?: v.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                    val label = translate(rawLabel)?.takeIf { it.isNotBlank() } ?: rawLabel
                    PluginVariableOption(value = v, label = label)
                }
                else -> null
            }
        }
        val rawHelpUrl = (helpUrl ?: link)?.trim()
        val safeHelpUrl = rawHelpUrl?.takeIf { url ->
            url.startsWith("https://", ignoreCase = true) && url.length > "https://".length
        }
        return PluginUserVariableSpec(
            key = cleanKey,
            name = translatedName,
            hint = translatedHint,
            secret = effectiveSecret,
            type = resolvedType,
            options = parsedOptions,
            helpUrl = safeHelpUrl,
            endpointListSpec = endpointListSpec,
        )
    }
}

@Serializable
data class ManifestWebAuth(
    val loginUrl: String,
    val userAgent: String? = null,
    val cookieDomains: List<String> = emptyList(),
    val requiredCookies: List<String> = emptyList(),
    val captureCookies: List<String> = emptyList(),
    val targetCookieVariable: String? = null,
    val hint: String? = null,
    val successUrlPatterns: List<String> = emptyList(),
    val autoCapture: Boolean = true,
) {
    fun toDomain(translate: (String?) -> String?): PluginWebAuthSpec? {
        val cleanUrl = loginUrl.trim()
        if (cleanUrl.isEmpty()) return null
        return PluginWebAuthSpec(
            loginUrl = cleanUrl,
            userAgent = userAgent?.trim()?.takeIf { it.isNotEmpty() },
            cookieDomains = cookieDomains.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.toImmutableList(),
            requiredCookies = requiredCookies.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.toImmutableList(),
            captureCookies = captureCookies.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.toImmutableList(),
            targetCookieVariable = targetCookieVariable?.trim()?.takeIf { it.isNotEmpty() },
            hint = translate(hint)?.takeIf { it.isNotBlank() },
            successUrlPatterns = successUrlPatterns.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.toImmutableList(),
            autoCapture = autoCapture,
        )
    }
}

@Serializable
data class ManifestQrAuth(
    val pollIntervalMs: Long = PluginQrAuthSpec.DEFAULT_POLL_INTERVAL_MS,
    val hint: String? = null,
) {
    fun toDomain(translate: (String?) -> String?): PluginQrAuthSpec = PluginQrAuthSpec(
        pollIntervalMs = pollIntervalMs.coerceAtLeast(PluginQrAuthSpec.MIN_POLL_INTERVAL_MS),
        hint = translate(hint)?.takeIf { it.isNotBlank() },
    )
}

@Serializable
data class ManifestLibrarySection(
    val id: String = "",
    val title: String = "",
    val subtitle: String? = null,
    val icon: String? = null,
    val itemType: String? = null,
    val requiresAuth: Boolean = false,
    val showInFavorites: Boolean = false,
    val supportsPlayAll: Boolean = true,
)

@Serializable
data class ManifestCustomSearchTab(
    val id: String = "",
    val title: String = "",
    val itemType: String? = null,
)

/**
 * Declarative `plugin.json` manifest for WeiloX `.zip` / `.wlxplugin` multi-file modular plugin packages.
 *
 * Supplies static metadata, policies, auth specs, and user variables, while the [main] CommonJS module
 * supplies runtime functions (and may omit duplicated metadata or provide fallback values).
 */
@Serializable
data class PluginPackageManifest(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val id: String? = null,
    val name: String,
    val version: String? = null,
    val author: String? = null,
    val description: String? = null,
    val kind: String = KIND_PRIMARY,
    val supportsMultiInstance: Boolean = false,
    val main: String = DEFAULT_MAIN_PATH,
    val icon: String? = null,
    val minHostVersion: String? = null,
    val minAppVersion: String? = null,
    val srcUrl: String? = null,
    val cacheControl: String? = null,
    val audioByteCachePolicy: String? = null,
    val supportedSearchType: List<String>? = null,
    val primaryKey: List<String>? = null,
    val networkPolicy: ManifestNetworkPolicy? = null,
    val requestPolicy: ManifestRequestPolicy? = null,
    val scrobblePolicy: ManifestScrobblePolicy? = null,
    val requestHeaders: List<ManifestRequestHeaderRule>? = null,
    val userVariables: List<ManifestUserVariable>? = null,
    val webAuth: ManifestWebAuth? = null,
    val qrAuth: ManifestQrAuth? = null,
    val librarySections: List<ManifestLibrarySection>? = null,
    val hiddenLibraryCategories: List<String>? = null,
    val customSearchTabs: List<ManifestCustomSearchTab>? = null,
    val customSearchTypes: List<ManifestCustomSearchTab>? = null,
) {
    val effectiveCustomSearchTabs: List<ManifestCustomSearchTab>?
        get() = customSearchTabs ?: customSearchTypes

    val effectiveMinHostVersion: String?
        get() = minHostVersion?.trim()?.takeIf { it.isNotEmpty() }
            ?: minAppVersion?.trim()?.takeIf { it.isNotEmpty() }

    val normalizedId: String?
        get() = id?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

    fun resolvedKind(): PluginKind = when (kind.trim().lowercase(Locale.ROOT)) {
        "", "primary", "musicfree" -> PluginKind.PRIMARY
        "lx_enhancer", "lx", "enhancer" -> PluginKind.LX_ENHANCER
        else -> throw IllegalArgumentException(
            "Unsupported plugin.json kind '$kind' (expected 'primary' or 'lx_enhancer')",
        )
    }

    fun validate() {
        require(schemaVersion == CURRENT_SCHEMA_VERSION) {
            "Unsupported plugin.json schemaVersion=$schemaVersion (supported: $CURRENT_SCHEMA_VERSION)"
        }
        require(name.isNotBlank()) { "plugin.json 'name' must not be blank" }
        resolvedKind()
        id?.trim()?.takeIf { it.isNotEmpty() }?.let { rawId ->
            require(isValidManifestId(rawId)) {
                "Invalid plugin.json 'id' ('$rawId'): must match ^[a-zA-Z0-9][a-zA-Z0-9._-]{1,63}$ without '..'"
            }
        }
        require(main.isNotBlank()) { "plugin.json 'main' must not be blank" }
        srcUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { url ->
            require(
                url.startsWith("https://", ignoreCase = true) ||
                    url.startsWith("http://", ignoreCase = true),
            ) {
                "plugin.json 'srcUrl' must start with http:// or https://"
            }
        }
        webAuth?.let { wa ->
            require(wa.loginUrl.isNotBlank()) { "plugin.json webAuth.loginUrl must not be blank" }
        }
        qrAuth?.let { qr ->
            require(qr.pollIntervalMs >= PluginQrAuthSpec.MIN_POLL_INTERVAL_MS) {
                "plugin.json qrAuth.pollIntervalMs (${qr.pollIntervalMs}) must be >= ${PluginQrAuthSpec.MIN_POLL_INTERVAL_MS}"
            }
        }
        scrobblePolicy?.validateErrors()?.firstOrNull()?.let { err ->
            throw IllegalArgumentException("plugin.json $err")
        }
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
        const val KIND_PRIMARY: String = "primary"
        const val KIND_LX_ENHANCER: String = "lx_enhancer"
        const val DEFAULT_MAIN_PATH: String = "index.js"
        const val MANIFEST_FILE_NAME: String = "plugin.json"

        private val MANIFEST_ID_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{1,63}$")

        private val manifestJson = Json {
            ignoreUnknownKeys = true
            isLenient = false
        }

        fun isValidManifestId(raw: String): Boolean {
            val trimmed = raw.trim()
            if (trimmed.contains("..")) return false
            return MANIFEST_ID_REGEX.matches(trimmed)
        }

        fun parseAndValidate(rawJson: String): PluginPackageManifest {
            val cleaned = rawJson.removePrefix("\uFEFF").trim()
            require(cleaned.isNotEmpty()) { "plugin.json is empty" }
            val parsed = try {
                manifestJson.decodeFromString(serializer(), cleaned)
            } catch (t: Throwable) {
                throw IllegalArgumentException("Invalid plugin.json: ${t.message ?: t::class.java.simpleName}", t)
            }
            parsed.validate()
            return parsed
        }
    }
}
