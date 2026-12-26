package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.pluginruntime.http.PluginRequestHeadersMatcher
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.DeviceAudioCapabilities
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import com.amplayer.navidrome.core.source.PluginStructuredLyricLine
import com.amplayer.navidrome.core.source.PluginStructuredLyricTrack
import com.amplayer.navidrome.core.source.PluginStructuredLyricWord
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import com.amplayer.navidrome.core.source.ResolvedStreamCandidate
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamResolutionHints
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/**
 * Pure JSON serialization and parsing helpers for extended `getMediaSource` options,
 * `getCoverArt` multi-endpoint failover candidates, and rich multi-track structured lyrics.
 */
internal object PluginMediaParitySupport {

    fun buildMediaSourceOptionsJson(
        qualityTier: AudioQualityTier,
        forceRefresh: Boolean,
        capabilities: DeviceAudioCapabilities,
        excludeCodecs: List<String>,
        preferCompatibleAudio: Boolean,
        hints: StreamResolutionHints?,
    ): JsonObject = buildJsonObject {
        put("qualityTier", JsonPrimitive(qualityTier.wireKey))
        put("maxTier", JsonPrimitive(qualityTier.wireKey))
        put("forceRefresh", JsonPrimitive(forceRefresh))
        put(
            "deviceAudioCapabilities",
            buildJsonObject {
                put("supportedMimeTypes", buildJsonArray { capabilities.supportedMimeTypes.forEach { add(JsonPrimitive(it)) } })
                put("supportsDolbyAtmos", JsonPrimitive(capabilities.supportsDolbyAtmos))
                put("supportsAc3", JsonPrimitive(capabilities.supportsAc3))
                put("supportsEac3", JsonPrimitive(capabilities.supportsEac3))
                put("supportsAlac", JsonPrimitive(capabilities.supportsAlac))
                put("drmSchemes", buildJsonArray { capabilities.drmSchemes.forEach { add(JsonPrimitive(it)) } })
                capabilities.supportedSabrVersion?.let { put("supportedSabrVersion", JsonPrimitive(it)) }
                put("sabrAudioContainers", buildJsonArray { capabilities.sabrAudioContainers.forEach { add(JsonPrimitive(it)) } })
            },
        )
        put("excludeCodecs", buildJsonArray { excludeCodecs.forEach { add(JsonPrimitive(it)) } })
        put("preferCompatibleAudio", JsonPrimitive(preferCompatibleAudio))
        if (hints != null) {
            put("purpose", JsonPrimitive(hints.purpose.wireKey))
            put("networkType", JsonPrimitive(hints.networkType.wireKey))
            hints.transcodeProfile?.let { profile ->
                put(
                    "transcodeProfile",
                    buildJsonObject {
                        put("format", JsonPrimitive(profile.format))
                        put("maxBitRateKbps", JsonPrimitive(profile.maxBitRateKbps))
                        put("isOriginalStream", JsonPrimitive(profile.isOriginalStream))
                    },
                )
            }
            hints.timeOffsetSec?.let { put("timeOffsetSec", JsonPrimitive(it)) }
            put("estimateContentLength", JsonPrimitive(hints.estimateContentLength))
            hints.sabr?.let { sabrHints ->
                put(
                    "sabr",
                    buildJsonObject {
                        put("version", JsonPrimitive(sabrHints.version))
                        put("audioContainers", buildJsonArray { sabrHints.normalizedAudioContainers().forEach { add(JsonPrimitive(it)) } })
                        sabrHints.positionMs?.let { put("positionMs", JsonPrimitive(it)) }
                        sabrHints.reloadContextBase64?.takeIf { it.isNotBlank() }?.let { put("reloadContextBase64", JsonPrimitive(it)) }
                        sabrHints.reloadToken?.takeIf { it.isNotBlank() }?.let { put("reloadToken", JsonPrimitive(it)) }
                    },
                )
            }
        }
    }

    fun parseFallbackStreamCandidates(element: JsonElement?): List<ResolvedStreamCandidate> {
        val array = element as? JsonArray ?: return emptyList()
        val out = ArrayList<ResolvedStreamCandidate>(array.size)
        val seenUrls = HashSet<String>()
        for (item in array) {
            val obj = item as? JsonObject ?: continue
            val uri = PluginPayloadCodec.normalizeHttpUrl(obj.str("url") ?: obj.str("uri")) ?: continue
            if (!seenUrls.add(uri)) continue
            out.add(
                ResolvedStreamCandidate(
                    uri = uri,
                    endpointId = obj.str("endpointId")?.trim()?.takeIf { it.isNotEmpty() },
                    headers = PluginPayloadCodec.parseStringMap(obj["headers"] as? JsonObject),
                ),
            )
        }
        return out
    }

    fun parseCoverArtCandidates(
        raw: JsonElement,
        sizePx: Int?,
        requestHeaders: List<PluginRequestHeaderRule>,
        userVariables: Map<String, String>,
        storageLookup: (String) -> String?,
        clockMs: () -> Long,
    ): List<ResolvedArtworkMedia> {
        val out = ArrayList<ResolvedArtworkMedia>()
        val seenUrls = HashSet<String>()

        fun appendCandidate(
            rawUrl: String?,
            explicitHeaders: Map<String, String>,
            endpointId: String?,
            expiresAtMs: Long?,
            cachePolicy: StreamCachePolicy,
        ) {
            val normalized = PluginPayloadCodec.normalizeHttpUrl(rawUrl) ?: return
            val sizedUrl = PluginRequestHeadersMatcher.substituteArtworkSize(normalized, sizePx)
            if (!seenUrls.add(sizedUrl)) return
            val declarativeHeaders = PluginRequestHeadersMatcher.resolveHeaders(
                url = sizedUrl,
                kind = PluginRequestHeaderKind.IMAGE,
                rules = requestHeaders,
                userVariables = userVariables,
                storageLookup = storageLookup,
            )
            val mergedHeaders = if (explicitHeaders.isEmpty()) {
                declarativeHeaders
            } else {
                LinkedHashMap(declarativeHeaders).apply { putAll(explicitHeaders) }
            }
            out.add(
                ResolvedArtworkMedia(
                    url = sizedUrl,
                    headers = mergedHeaders,
                    endpointId = endpointId,
                    expiresAtMs = expiresAtMs,
                    cachePolicy = cachePolicy,
                ),
            )
        }

        when (raw) {
            is JsonPrimitive -> {
                if (raw.isString) {
                    appendCandidate(
                        rawUrl = raw.contentOrNull,
                        explicitHeaders = emptyMap(),
                        endpointId = null,
                        expiresAtMs = null,
                        cachePolicy = StreamCachePolicy.ALLOW,
                    )
                }
            }
            is JsonObject -> {
                val expiresInSec = raw.long("expiresInSec") ?: raw.long("expires")
                val expiresAtMs = expiresInSec?.takeIf { it > 0L }?.let { clockMs() + it * 1_000L }
                val cachePolicy = StreamCachePolicy.fromWireKey(raw.str("cacheControl")) ?: StreamCachePolicy.ALLOW
                val primaryHeaders = PluginPayloadCodec.parseStringMap(raw["headers"] as? JsonObject)
                val primaryEndpointId = raw.str("endpointId")?.trim()?.takeIf { it.isNotEmpty() }
                appendCandidate(
                    rawUrl = raw.str("url") ?: raw.str("uri"),
                    explicitHeaders = primaryHeaders,
                    endpointId = primaryEndpointId,
                    expiresAtMs = expiresAtMs,
                    cachePolicy = cachePolicy,
                )
                for (arrayKey in listOf("candidates", "fallbackCandidates")) {
                    val candidates = raw[arrayKey] as? JsonArray ?: continue
                    for (elem in candidates) {
                        val cObj = elem as? JsonObject ?: continue
                        appendCandidate(
                            rawUrl = cObj.str("url") ?: cObj.str("uri"),
                            explicitHeaders = PluginPayloadCodec.parseStringMap(cObj["headers"] as? JsonObject),
                            endpointId = cObj.str("endpointId")?.trim()?.takeIf { it.isNotEmpty() },
                            expiresAtMs = expiresAtMs,
                            cachePolicy = cachePolicy,
                        )
                    }
                }
            }
            else -> Unit
        }
        return out
    }

    fun parseStructuredLyricLines(element: JsonElement?, depth: Int = 0): List<PluginStructuredLyricLine> {
        val array = element as? JsonArray ?: return emptyList()
        val out = ArrayList<PluginStructuredLyricLine>(array.size)
        for (elem in array) {
            val obj = elem as? JsonObject ?: continue
            val startMs = (obj.long("startMs") ?: obj.long("start") ?: obj.long("time") ?: continue)
                .coerceAtLeast(0L)
            val rawWords = obj["words"] as? JsonArray
            val parsedWords = ArrayList<PluginStructuredLyricWord>()
            if (rawWords != null) {
                for (wElem in rawWords) {
                    val wObj = wElem as? JsonObject ?: continue
                    val wText = wObj.str("text") ?: wObj.str("word") ?: continue
                    val wStart = (wObj.long("startMs") ?: wObj.long("start") ?: startMs).coerceAtLeast(0L)
                    val wEnd = (
                        wObj.long("endMs")
                            ?: wObj.long("end")
                            ?: wObj.long("duration")?.let { wStart + it }
                            ?: wStart
                        ).coerceAtLeast(wStart)
                    val wRoman = (
                        wObj.str("romanization")
                            ?: wObj.str("romaji")
                            ?: wObj.str("roma")
                            ?: wObj.str("pronunciation")
                            ?: wObj.str("jyutping")
                        )?.trim()?.takeIf { it.isNotEmpty() }
                    val wRuby = (wObj.str("ruby") ?: wObj.str("furigana"))
                        ?.trim()?.takeIf { it.isNotEmpty() }
                    parsedWords.add(
                        PluginStructuredLyricWord(
                            startMs = wStart,
                            endMs = wEnd,
                            text = wText,
                            romanization = wRoman,
                            ruby = wRuby,
                        ),
                    )
                }
            }
            val explicitText = obj.str("text").orEmpty()
            val effectiveText = explicitText.ifEmpty { parsedWords.joinToString("") { it.text } }
            val backgroundLines = if (depth == 0) {
                parseStructuredLyricLines(obj["backgroundLines"] ?: obj["bgLines"], depth = 1)
            } else {
                emptyList()
            }
            if (effectiveText.isBlank() && parsedWords.isEmpty() && backgroundLines.isEmpty()) continue
            val endMs = (
                obj.long("endMs")
                    ?: obj.long("end")
                    ?: obj.long("duration")?.let { startMs + it }
                    ?: parsedWords.lastOrNull()?.endMs
                    ?: startMs
                ).coerceAtLeast(startMs)
            val translation = (obj.str("translation") ?: obj.str("tlyric"))?.takeIf { it.isNotBlank() }
            val romanization = (obj.str("romanization") ?: obj.str("romaji") ?: obj.str("roma"))?.takeIf { it.isNotBlank() }
            val voiceAgent = (obj.str("voiceAgent") ?: obj.str("agent") ?: obj.str("voice"))
                ?.trim()?.takeIf { it.isNotEmpty() }
            out.add(
                PluginStructuredLyricLine(
                    startMs = startMs,
                    endMs = endMs,
                    text = effectiveText,
                    translation = translation,
                    romanization = romanization,
                    voiceAgent = voiceAgent,
                    words = parsedWords,
                    backgroundLines = backgroundLines,
                ),
            )
        }
        return out
    }

    fun parseStructuredLyricTracks(element: JsonElement?): List<PluginStructuredLyricTrack> {
        val array = element as? JsonArray ?: return emptyList()
        val out = ArrayList<PluginStructuredLyricTrack>(array.size)
        for (elem in array) {
            val obj = elem as? JsonObject ?: continue
            val lines = parseStructuredLyricLines(obj["lines"] ?: obj["line"])
            if (lines.isEmpty()) continue
            out.add(
                PluginStructuredLyricTrack(
                    lang = obj.str("lang")?.trim()?.takeIf { it.isNotEmpty() },
                    kind = obj.str("kind")?.trim()?.takeIf { it.isNotEmpty() },
                    synced = obj.bool("synced") ?: true,
                    offsetMs = obj.long("offsetMs") ?: obj.long("offset") ?: 0L,
                    displayTitle = obj.str("displayTitle")?.trim()?.takeIf { it.isNotEmpty() },
                    displayArtist = obj.str("displayArtist")?.trim()?.takeIf { it.isNotEmpty() },
                    lines = lines,
                ),
            )
        }
        return out
    }
}
