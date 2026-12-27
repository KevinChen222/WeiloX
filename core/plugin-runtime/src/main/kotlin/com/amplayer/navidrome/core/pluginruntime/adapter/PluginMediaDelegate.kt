package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.http.PluginRequestHeadersMatcher
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.DeviceAudioCapabilities
import com.amplayer.navidrome.core.source.HostAccessDecision
import com.amplayer.navidrome.core.source.HostAllowlistMatcher
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import com.amplayer.navidrome.core.source.PluginDrmConfig
import com.amplayer.navidrome.core.source.PluginDrmLicenseRequest
import com.amplayer.navidrome.core.source.PluginDrmScheme
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import com.amplayer.navidrome.core.source.PluginSabrConfig
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.PluginStructuredLyricLine
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamMediaFormat
import com.amplayer.navidrome.core.source.StreamResolutionHints
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/**
 * Handles stream media URL resolution, DRM license hook execution, raw/word-synced lyrics
 * resolution, quality catalog queries, and `{size}` + declarative header artwork resolution.
 */
internal class PluginMediaDelegate(
    private val invoker: PluginMethodInvoker,
    private val payloadCodec: PluginPayloadCodec,
    private val clockMs: () -> Long,
    private val deviceAudioCapabilitiesProvider: () -> DeviceAudioCapabilities = { DeviceAudioCapabilities() },
) {
    suspend fun getMediaSource(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        song: Song,
        qualityTier: AudioQualityTier,
        cachePolicyDefault: StreamCachePolicy = StreamCachePolicy.NO_STORE,
        audioByteCachePolicyDefault: StreamCachePolicy = StreamCachePolicy.ALLOW,
        codeBundle: PluginCodeBundle? = null,
        networkPolicy: PluginNetworkPolicy = PluginNetworkPolicy.UNRESTRICTED,
        forceRefresh: Boolean = false,
        hasAcquireDrmLicenseHook: Boolean? = null,
        hints: StreamResolutionHints? = null,
    ): ResolvedStreamMedia? {
        val effectiveForceRefresh = forceRefresh || (hints?.forceRefresh == true)
        val effectiveCapabilities = hints?.deviceAudioCapabilities ?: deviceAudioCapabilitiesProvider()
        val normalizedExcludeCodecs = hints?.normalizedExcludeCodecs().orEmpty()
        val effectivePreferCompatibleAudio = hints?.preferCompatibleAudio ?: false
        val itemJson = payloadCodec.restoreSongPayload(song)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_MEDIA_SOURCE,
            args = buildJsonArray {
                add(itemJson)
                add(JsonPrimitive(qualityTier.musicFreeKey))
                add(
                    PluginMediaParitySupport.buildMediaSourceOptionsJson(
                        qualityTier = qualityTier,
                        forceRefresh = effectiveForceRefresh,
                        capabilities = effectiveCapabilities,
                        excludeCodecs = normalizedExcludeCodecs,
                        preferCompatibleAudio = effectivePreferCompatibleAudio,
                        hints = hints,
                    ),
                )
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject ?: return null
        val rawStreamFormat = obj.str("streamFormat") ?: obj.str("formatType")
        val rawSabrElement = obj["sabr"]?.takeUnless { it is JsonNull }
        val parsedStreamFormat = StreamMediaFormat.fromWireKey(rawStreamFormat)
        if (!rawStreamFormat.isNullOrBlank() && parsedStreamFormat == null) {
            throw PluginSourceException(
                code = PluginErrorCode.UNSUPPORTED,
                message = "Unsupported streamFormat '$rawStreamFormat' declared by plugin",
            )
        }
        if (rawStreamFormat.isNullOrBlank() && rawSabrElement != null) {
            throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "SABR configuration requires explicit streamFormat='sabr'",
            )
        }
        val streamFormat = parsedStreamFormat ?: StreamMediaFormat.PROGRESSIVE

        val url = if (streamFormat == StreamMediaFormat.SABR) {
            PluginSabrConfigParser.validateEntryUrl(rawUrl = obj.str("url"), networkPolicy = networkPolicy)
        } else {
            PluginPayloadCodec.normalizeHttpUrl(obj.str("url")) ?: return null
        }

        val rawHeaders = PluginPayloadCodec.parseStringMap(obj["headers"] as? JsonObject)
        val headers = if (streamFormat == StreamMediaFormat.SABR) {
            rawHeaders.filter { (k, v) -> PluginRequestHeaderRule.isSafeHeader(k, v) }
        } else {
            rawHeaders
        }
        val isPreview = obj.bool("isPreview") ?: false
        val expiresInSec = obj.long("expiresInSec") ?: obj.long("expires")
        val expiresAtMs = if (streamFormat == StreamMediaFormat.SABR) {
            if (expiresInSec == null || expiresInSec < PluginSabrConfig.MIN_TTL_SECONDS) {
                throw PluginSourceException(
                    code = PluginErrorCode.INVALID_RESPONSE,
                    message = "SABR stream requires expiresInSec >= ${PluginSabrConfig.MIN_TTL_SECONDS}",
                )
            }
            val boundedTtlSec = expiresInSec.coerceAtMost(PluginSabrConfig.MAX_TTL_SECONDS)
            clockMs() + boundedTtlSec * 1_000L
        } else if (expiresInSec != null && expiresInSec > 0L) {
            clockMs() + expiresInSec * 1_000L
        } else {
            clockMs() + DEFAULT_STREAM_TTL_MS
        }
        val actualQuality = AudioQualityTier.fromWireKey(obj.str("quality")) ?: qualityTier
        val mimeType = obj.str("mimeType") ?: obj.str("contentType")
        val bitrateBps = (obj.int("bitrateBps") ?: obj.int("bitrate") ?: obj.int("br")
            ?: obj.int("bitrateKbps")?.takeIf { it > 0 }?.times(1_000))
            ?.takeIf { it > 0 }
        val sampleRateHz = (obj.int("sampleRateHz") ?: obj.int("sampleRate") ?: obj.int("sr"))
            ?.takeIf { it > 0 }
        val bitDepth = (obj.int("bitDepth") ?: obj.int("bitsPerSample"))
            ?.takeIf { it > 0 }
        val drm = parseDrmConfig(
            element = obj["drm"],
            networkPolicy = networkPolicy,
            hasAcquireDrmLicenseHook = hasAcquireDrmLicenseHook,
        )
        val sabrConfig = if (streamFormat == StreamMediaFormat.SABR) {
            if (drm != null) {
                throw PluginSourceException(
                    code = PluginErrorCode.UNSUPPORTED,
                    message = "DRM-protected SABR streams are not supported",
                )
            }
            PluginSabrConfigParser.parseConfig(rawSabrElement)
        } else {
            null
        }

        val parsedUrlPolicy = StreamCachePolicy.fromWireKey(
            obj.str("cacheControl") ?: obj.str("urlCachePolicy"),
        ) ?: cachePolicyDefault
        val effectiveUrlCachePolicy = if (isPreview || drm != null || sabrConfig != null) {
            StreamCachePolicy.NO_STORE
        } else {
            parsedUrlPolicy
        }
        val parsedBytePolicy = StreamCachePolicy.fromWireKey(
            obj.str("audioByteCachePolicy"),
        ) ?: audioByteCachePolicyDefault
        val effectiveAudioByteCachePolicy = if (isPreview || sabrConfig != null) {
            StreamCachePolicy.NO_STORE
        } else {
            parsedBytePolicy
        }
        val explicitAllowDownload = obj.bool("allowDownload") ?: true
        val explicitAllowPreload = obj.bool("allowPreload") ?: true
        val preferChunkedRange = if (sabrConfig != null) false else obj.bool("preferChunkedRange")
        val chunkSizeBytes = if (sabrConfig != null) null else obj.long("chunkSizeBytes")?.takeIf { it > 0L }

        return ResolvedStreamMedia(
            uri = url,
            headers = headers,
            expiresAtMs = expiresAtMs,
            actualQuality = actualQuality,
            isPreview = isPreview,
            cachePolicy = effectiveUrlCachePolicy,
            mimeType = mimeType,
            bitrateBps = bitrateBps,
            sampleRateHz = sampleRateHz,
            bitDepth = bitDepth,
            audioByteCachePolicy = effectiveAudioByteCachePolicy,
            streamFormat = streamFormat,
            drm = drm,
            allowDownload = if (drm != null || sabrConfig != null || isPreview) false else explicitAllowDownload,
            allowPreload = if (sabrConfig != null || isPreview) false else explicitAllowPreload,
            preferChunkedRange = preferChunkedRange,
            chunkSizeBytes = chunkSizeBytes,
            sabr = sabrConfig,
            endpointId = obj.str("endpointId")?.trim()?.takeIf { it.isNotEmpty() },
            supportsTranscodeOffsetSeek = obj.bool("supportsTranscodeOffsetSeek") ?: false,
            fallbackCandidates = PluginMediaParitySupport.parseFallbackStreamCandidates(obj["fallbackCandidates"]),
            cacheIdentityKey = ResolvedStreamMedia.sanitizeCacheIdentityKey(obj.str("cacheIdentityKey")),
        )
    }

    /**
     * Executes the optional `acquireDrmLicense(request)` sandbox hook.
     * License challenges, returned keys, and headers are never logged.
     */
    suspend fun acquireDrmLicense(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        request: PluginDrmLicenseRequest,
        codeBundle: PluginCodeBundle? = null,
    ): ByteArray {
        val requestJson = buildJsonObject {
            put("scheme", JsonPrimitive(request.scheme.wireKey))
            put("keyRequestBase64", JsonPrimitive(request.keyRequestBase64))
            request.defaultUrl?.takeIf { it.isNotBlank() }?.let { put("defaultUrl", JsonPrimitive(it)) }
            put("requestType", JsonPrimitive(request.requestType))
            request.contextJson?.takeIf { it.isNotBlank() }?.let { rawCtx ->
                val parsedCtx = runSuspendCatching { CONTEXT_JSON.parseToJsonElement(rawCtx) }.getOrNull()
                put("context", parsedCtx ?: JsonPrimitive(rawCtx))
            }
            request.licenseUrl?.takeIf { it.isNotBlank() }?.let { put("licenseUrl", JsonPrimitive(it)) }
            request.keyServerUrl?.takeIf { it.isNotBlank() }?.let { put("keyServerUrl", JsonPrimitive(it)) }
            request.initDataBase64?.takeIf { it.isNotBlank() }?.let { put("initDataBase64", JsonPrimitive(it)) }
            val normalizedKeyIds = request.keyIds.map { it.trim() }.filter { it.isNotEmpty() }
            if (normalizedKeyIds.isNotEmpty()) {
                put(
                    "keyIds",
                    buildJsonArray { normalizedKeyIds.forEach { kid -> add(JsonPrimitive(kid)) } },
                )
            }
        }
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.ACQUIRE_DRM_LICENSE,
            args = buildJsonArray { add(requestJson) },
            codeBundle = codeBundle,
        )
        val licenseBase64 = when (raw) {
            is JsonPrimitive -> raw.contentOrNull?.trim()
            is JsonObject -> (raw.str("licenseBase64") ?: raw.str("license"))?.trim()
            else -> null
        }?.takeIf { it.isNotEmpty() }
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "Plugin acquireDrmLicense returned an empty license payload",
            )
        return PluginSabrConfigParser.decodeBase64Flexible(licenseBase64)
            ?: throw PluginSourceException(
                code = PluginErrorCode.INVALID_RESPONSE,
                message = "Plugin acquireDrmLicense returned invalid base64 license data",
            )
    }

    private fun parseDrmConfig(
        element: JsonElement?,
        networkPolicy: PluginNetworkPolicy,
        hasAcquireDrmLicenseHook: Boolean? = null,
    ): PluginDrmConfig? {
        if (element == null || element is JsonNull) return null
        val drmObj = element as? JsonObject ?: return null
        val scheme = PluginDrmScheme.fromWireKey(drmObj.str("scheme"))
            ?: throw PluginSourceException(
                code = PluginErrorCode.UNSUPPORTED,
                message = "Unsupported DRM scheme declared by plugin",
            )
        val rawLicenseUrl = drmObj.str("licenseUrl") ?: drmObj.str("url")
        val licenseUrl = if (!rawLicenseUrl.isNullOrBlank()) {
            val normalized = PluginPayloadCodec.normalizeHttpUrl(rawLicenseUrl)
                ?: throw PluginSourceException(
                    code = PluginErrorCode.INVALID_RESPONSE,
                    message = "Invalid DRM licenseUrl declared by plugin",
                )
            val host = HostAllowlistMatcher.extractHost(normalized)
                ?: throw PluginSourceException(
                    code = PluginErrorCode.INVALID_RESPONSE,
                    message = "Invalid DRM licenseUrl host declared by plugin",
                )
            val decision = HostAllowlistMatcher.checkHostAccess(host, networkPolicy)
            if (decision != HostAccessDecision.ALLOWED) {
                throw PluginSourceException(
                    code = PluginErrorCode.UNSUPPORTED,
                    message = "DRM licenseUrl host '$host' is blocked by plugin networkPolicy ($decision)",
                )
            }
            normalized
        } else {
            null
        }
        val licenseHeaders = PluginPayloadCodec.parseStringMap(
            (drmObj["licenseHeaders"] as? JsonObject) ?: (drmObj["headers"] as? JsonObject),
        )
        val serverCertificateBase64 = (drmObj.str("serverCertificateBase64") ?: drmObj.str("serverCertificate"))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val multiSession = drmObj.bool("multiSession") ?: false
        val usePluginLicenseHook = drmObj.bool("usePluginLicenseHook") ?: false
        if (usePluginLicenseHook && hasAcquireDrmLicenseHook == false) {
            throw PluginSourceException(
                code = PluginErrorCode.UNSUPPORTED,
                message = "Plugin enabled drm.usePluginLicenseHook but does not export acquireDrmLicense",
            )
        }
        val keyRequestContextJson = drmObj["context"]
            ?.takeUnless { it is JsonNull }
            ?.let { elem -> if (elem is JsonPrimitive && elem.isString) elem.content else elem.toString() }
            ?: drmObj.str("keyRequestContextJson")
        return PluginDrmConfig(
            scheme = scheme,
            licenseUrl = licenseUrl,
            licenseHeaders = licenseHeaders,
            serverCertificateBase64 = serverCertificateBase64,
            multiSession = multiSession,
            usePluginLicenseHook = usePluginLicenseHook,
            keyRequestContextJson = keyRequestContextJson,
        )
    }

    suspend fun getLyric(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        song: Song,
        sourceLabel: String? = null,
        codeBundle: PluginCodeBundle? = null,
    ): PluginRawLyrics? {
        val itemJson = payloadCodec.restoreSongPayload(song)
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_LYRIC,
            args = buildJsonArray { add(itemJson) },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject ?: return null
        val result = PluginRawLyrics(
            rawLrc = obj.str("rawLrc") ?: obj.str("lrc"),
            translation = obj.str("translation") ?: obj.str("tlyric"),
            romanization = obj.str("romanization") ?: obj.str("romalrc") ?: obj.str("romaji") ?: obj.str("roma"),
            rawYrc = obj.str("rawYrc") ?: obj.str("yrc"),
            sourceLabel = sourceLabel,
            offsetMs = obj.long("offsetMs") ?: obj.long("offset") ?: 0L,
            lang = obj.str("lang")?.trim()?.takeIf { it.isNotEmpty() },
            lines = parseStructuredLyricLines(obj["lines"]),
            structuredTracks = PluginMediaParitySupport.parseStructuredLyricTracks(obj["structuredTracks"]),
        )
        return result.takeUnless { it.isEmpty }
    }

    suspend fun getCoverArt(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        coverArtId: String,
        sizePx: Int? = null,
        requestHeaders: List<PluginRequestHeaderRule> = emptyList(),
        storageLookup: (String) -> String? = { null },
        codeBundle: PluginCodeBundle? = null,
    ): List<ResolvedArtworkMedia> {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_COVER_ART,
            args = buildJsonArray {
                add(JsonPrimitive(coverArtId))
                if (sizePx != null && sizePx > 0) add(JsonPrimitive(sizePx))
            },
            codeBundle = codeBundle,
        )
        return PluginMediaParitySupport.parseCoverArtCandidates(
            raw = raw,
            sizePx = sizePx,
            requestHeaders = requestHeaders,
            userVariables = userVariables,
            storageLookup = storageLookup,
            clockMs = clockMs,
        )
    }

    suspend fun getAnimatedArtwork(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        album: Album,
        requestHeaders: List<PluginRequestHeaderRule> = emptyList(),
        storageLookup: (String) -> String? = { null },
        codeBundle: PluginCodeBundle? = null,
    ): PluginAnimatedArtworkSpec? {
        val raw = invoker.callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = PluginHookRegistry.GET_ANIMATED_ARTWORK,
            args = buildJsonArray { add(payloadCodec.restoreAlbumPayload(album)) },
            codeBundle = codeBundle,
        )
        return PluginAnimatedArtworkParser.parse(raw, requestHeaders, userVariables, storageLookup)
    }

    suspend fun getAvailableQualities(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        song: Song,
        supportsQualityCatalog: Boolean,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<AudioQualityTier> {
        if (supportsQualityCatalog) {
            val raw = invoker.callMethod(
                pluginId = pluginId,
                scriptCode = scriptCode,
                userVariables = userVariables,
                methodPath = PluginHookRegistry.GET_AVAILABLE_QUALITIES,
                args = buildJsonArray { add(payloadCodec.restoreSongPayload(song)) },
                codeBundle = codeBundle,
            )
            val parsed = parseQualityTierList(raw)
            if (parsed.isNotEmpty()) {
                return parsed.toImmutableList()
            }
        }
        return extractQualitiesFromPayload(song.sourcePayloadJson).toImmutableList()
    }

    fun resolveArtwork(
        coverArtId: String,
        sizePx: Int? = null,
        requestHeaders: List<PluginRequestHeaderRule> = emptyList(),
        userVariables: Map<String, String> = emptyMap(),
        storageLookup: (String) -> String? = { null },
    ): ResolvedArtworkMedia? {
        val normalizedUrl = PluginPayloadCodec.normalizeHttpUrl(coverArtId) ?: return null
        val sizedUrl = PluginRequestHeadersMatcher.substituteArtworkSize(normalizedUrl, sizePx)
        val matchedHeaders = PluginRequestHeadersMatcher.resolveHeaders(
            url = sizedUrl,
            kind = PluginRequestHeaderKind.IMAGE,
            rules = requestHeaders,
            userVariables = userVariables,
            storageLookup = storageLookup,
        )
        return ResolvedArtworkMedia(url = sizedUrl, headers = matchedHeaders)
    }

    fun extractQualitiesFromPayload(payloadJson: String?): List<AudioQualityTier> {
        val obj = payloadCodec.parsePayloadObject(payloadJson)
        val elem = obj["qualities"] ?: obj["qualitys"] ?: return emptyList()
        return parseQualityTierList(elem)
    }

    private fun parseQualityTierList(element: JsonElement?): List<AudioQualityTier> {
        val rawKeys: List<String> = when (element) {
            is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            is JsonObject -> {
                val nested = (element["qualities"] as? JsonArray) ?: (element["data"] as? JsonArray)
                if (nested != null) {
                    nested.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                } else {
                    element.entries.mapNotNull { (k, v) ->
                        if (v is JsonNull) null else k
                    }
                }
            }
            else -> emptyList()
        }
        val matched = rawKeys.mapNotNull { AudioQualityTier.fromWireKey(it) }.toSet()
        return AudioQualityTier.CEILING_ORDER.filter { it in matched }
    }

    companion object {
        private const val DEFAULT_STREAM_TTL_MS: Long = 10 * 60 * 1000L
        private val CONTEXT_JSON = Json { ignoreUnknownKeys = true; isLenient = true }

        fun parseStructuredLyricLines(element: JsonElement?): List<PluginStructuredLyricLine> =
            PluginMediaParitySupport.parseStructuredLyricLines(element)
    }
}
