package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PlaybackBackendMode
import com.amplayer.navidrome.core.source.PluginCustomSearchTab
import com.amplayer.navidrome.core.source.PluginEndpointListSpec
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginPackageFormat
import com.amplayer.navidrome.core.source.PluginQrAuthSpec
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.PluginVariableOption
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamCachePolicy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Serializable
internal data class PersistedUserVarDto(
    val key: String,
    val name: String,
    val hint: String? = null,
    val secret: Boolean = false,
    val type: String? = null,
    val options: List<PluginVariableOption> = emptyList(),
    val helpUrl: String? = null,
    val endpointListSpec: PluginEndpointListSpec? = null,
)

@Serializable
internal data class PersistedWebAuthDto(
    val loginUrl: String,
    val userAgent: String? = null,
    val cookieDomains: List<String> = emptyList(),
    val requiredCookies: List<String> = emptyList(),
    val captureCookies: List<String> = emptyList(),
    val targetCookieVariable: String? = null,
    val hint: String? = null,
    val successUrlPatterns: List<String> = emptyList(),
    val autoCapture: Boolean = true,
)

@Serializable
internal data class PersistedQrAuthDto(
    val pollIntervalMs: Long = PluginQrAuthSpec.DEFAULT_POLL_INTERVAL_MS,
    val hint: String? = null,
)

@Serializable
internal data class PersistedAuthSpecDto(
    val userVariables: List<PersistedUserVarDto> = emptyList(),
    val webAuth: PersistedWebAuthDto? = null,
    val qrAuth: PersistedQrAuthDto? = null,
    val supportsAuthStatus: Boolean = false,
    val supportsLogout: Boolean = false,
)

@Serializable
internal data class PersistedLxInfoDto(
    val supportedSourceKeys: List<String> = emptyList(),
    val supportedQualitiesBySource: Map<String, List<String>> = emptyMap(),
)

/**
 * Serializes [SourceCapabilities] in `registry.json` while preserving legacy v1-v4 missing-field
 * defaults (`supportsDownload = true`, `supportsPreload = true`) and tolerating unknown
 * [PlaybackBackendMode] enum names on downgrade.
 */
internal object PluginPersistedCapabilitiesSerializer :
    JsonTransformingSerializer<SourceCapabilities>(SourceCapabilities.serializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement {
        val obj = element as? JsonObject ?: return element
        val rawMode = (obj["playbackBackendMode"] as? JsonPrimitive)?.contentOrNull
        val validMode = rawMode != null && runCatching { PlaybackBackendMode.valueOf(rawMode) }.isSuccess
        val needsDownloadDefault = "supportsDownload" !in obj
        val needsPreloadDefault = "supportsPreload" !in obj
        if (validMode && !needsDownloadDefault && !needsPreloadDefault) return obj
        return buildJsonObject {
            for ((k, v) in obj) put(k, v)
            if (!validMode) put("playbackBackendMode", JsonPrimitive(PlaybackBackendMode.MEDIA3_URL.name))
            if (needsDownloadDefault) put("supportsDownload", JsonPrimitive(true))
            if (needsPreloadDefault) put("supportsPreload", JsonPrimitive(true))
        }
    }
}

@Serializable
internal data class PersistedPluginPackageDto(
    val packageId: String,
    val name: String,
    val author: String? = null,
    val version: String? = null,
    val description: String? = null,
    val srcUrl: String? = null,
    val kind: PluginKind = PluginKind.PRIMARY,
    val supportsMultiInstance: Boolean = false,
    val packageFormat: PluginPackageFormat = PluginPackageFormat.SINGLE_JS,
    val activeRevision: String? = null,
    val entryModulePath: String? = null,
    val contentSha256: String? = null,
    val iconFileName: String? = null,
    val packageFileCount: Int = 1,
    val minHostVersion: String? = null,
    @Serializable(with = PluginPersistedCapabilitiesSerializer::class)
    val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
    val authSpec: PersistedAuthSpecDto = PersistedAuthSpecDto(),
    val networkPolicy: PluginNetworkPolicy = PluginNetworkPolicy.UNRESTRICTED,
    val requestPolicy: PluginRequestPolicy = PluginRequestPolicy.DEFAULT,
    val scrobblePolicy: PluginScrobblePolicy = PluginScrobblePolicy.DEFAULT,
    val defaultAudioByteCachePolicy: String = StreamCachePolicy.ALLOW.name,
    val defaultUrlCachePolicy: String? = null,
    val requestHeaders: List<PluginRequestHeaderRule> = emptyList(),
    val supportedSearchTypes: List<String> = emptyList(),
    val declaredDomains: List<String> = emptyList(),
    val librarySections: List<PluginLibrarySectionSpec> = emptyList(),
    val hiddenLibraryCategories: List<String> = emptyList(),
    val customSearchTabs: List<PluginCustomSearchTab> = emptyList(),
    val lxInfo: PersistedLxInfoDto? = null,
    val etag: String? = null,
    val lastModified: String? = null,
    val availableUpdateVersion: String? = null,
    val lastUpdateCheckMs: Long = 0L,
    val installedAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
)

@Serializable
internal data class PersistedPluginRecordDto(
    val pluginId: String,
    val name: String,
    val author: String? = null,
    val version: String? = null,
    val description: String? = null,
    val srcUrl: String? = null,
    val kind: PluginKind = PluginKind.PRIMARY,
    val enabled: Boolean = true,
    @Serializable(with = PluginPersistedCapabilitiesSerializer::class)
    val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
    val supportedSearchTypes: List<String> = emptyList(),
    val declaredDomains: List<String> = emptyList(),
    val authSpec: PersistedAuthSpecDto = PersistedAuthSpecDto(),
    val requestPolicy: PluginRequestPolicy = PluginRequestPolicy.DEFAULT,
    val scrobblePolicy: PluginScrobblePolicy = PluginScrobblePolicy.DEFAULT,
    val defaultAudioByteCachePolicy: String = StreamCachePolicy.ALLOW.name,
    val defaultUrlCachePolicy: String? = null,
    val networkPolicy: PluginNetworkPolicy = PluginNetworkPolicy.UNRESTRICTED,
    val requestHeaders: List<PluginRequestHeaderRule> = emptyList(),
    val minHostVersion: String? = null,
    val etag: String? = null,
    val lastModified: String? = null,
    val lastUpdateCheckMs: Long = 0L,
    val availableUpdateVersion: String? = null,
    val attachedEnhancerId: String? = null,
    val lxInfo: PersistedLxInfoDto? = null,
    val installedAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
    val packageFormat: PluginPackageFormat = PluginPackageFormat.SINGLE_JS,
    val entryModulePath: String? = null,
    val iconFileName: String? = null,
    val packageFileCount: Int = 1,
    val contentSha256: String? = null,
    val activeRevision: String? = null,
    val librarySections: List<PluginLibrarySectionSpec> = emptyList(),
    val hiddenLibraryCategories: List<String> = emptyList(),
    val customSearchTabs: List<PluginCustomSearchTab> = emptyList(),
    val packageId: String? = null,
    val instanceId: String? = null,
    val instanceName: String? = null,
    val supportsMultiInstance: Boolean = false,
)

internal data class PluginUpdateHttpMeta(
    val etag: String? = null,
    val lastModified: String? = null,
)

@Serializable
internal data class PluginRegistryFileDto(
    val version: Int = 1,
    val packages: List<PersistedPluginPackageDto> = emptyList(),
    val plugins: List<PersistedPluginRecordDto> = emptyList(),
)

internal fun PersistedPluginRecordDto.resolvedPackageId(): String =
    packageId?.trim()?.takeIf { it.isNotEmpty() } ?: pluginId.substringBefore(ServerId.INSTANCE_SEPARATOR)

internal fun parseManifestSupportsMultiInstance(manifestRawJson: String, json: Json): Boolean =
    runCatching {
        json.parseToJsonElement(manifestRawJson)
            .jsonObject["supportsMultiInstance"]
            ?.jsonPrimitive
            ?.booleanOrNull == true
    }.getOrDefault(false)
