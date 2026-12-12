package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.http.PluginRequestHeadersMatcher
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import com.amplayer.navidrome.core.source.PluginStructuredLyricLine
import com.amplayer.navidrome.core.source.PluginStructuredLyricWord
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.StreamCachePolicy
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/**
 * Handles stream media URL resolution, raw/word-synced lyrics resolution, quality catalog queries,
 * and `{size}` + declarative header artwork resolution.
 */
internal class PluginMediaDelegate(
    private val invoker: PluginMethodInvoker,
    private val payloadCodec: PluginPayloadCodec,
    private val clockMs: () -> Long,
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
    ): ResolvedStreamMedia? {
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
                    buildJsonObject {
                        put("qualityTier", JsonPrimitive(qualityTier.wireKey))
                        put("maxTier", JsonPrimitive(qualityTier.wireKey))
                    },
                )
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject ?: return null
        val url = PluginPayloadCodec.normalizeHttpUrl(obj.str("url")) ?: return null
        val headers = PluginPayloadCodec.parseStringMap(obj["headers"] as? JsonObject)
        val isPreview = obj.bool("isPreview") ?: false
        val expiresInSec = obj.long("expiresInSec") ?: obj.long("expires")
        val expiresAtMs = if (expiresInSec != null && expiresInSec > 0L) {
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
        val parsedUrlPolicy = StreamCachePolicy.fromWireKey(
            obj.str("cacheControl") ?: obj.str("urlCachePolicy"),
        ) ?: cachePolicyDefault
        val effectiveUrlCachePolicy = if (isPreview) StreamCachePolicy.NO_STORE else parsedUrlPolicy
        val parsedBytePolicy = StreamCachePolicy.fromWireKey(
            obj.str("audioByteCachePolicy"),
        ) ?: audioByteCachePolicyDefault
        val effectiveAudioByteCachePolicy = if (isPreview) StreamCachePolicy.NO_STORE else parsedBytePolicy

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
            rawYrc = obj.str("rawYrc") ?: obj.str("yrc"),
            sourceLabel = sourceLabel,
            lines = parseStructuredLyricLines(obj["lines"]),
        )
        return result.takeUnless { it.isEmpty }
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

        fun parseStructuredLyricLines(element: JsonElement?): List<PluginStructuredLyricLine> {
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
                        parsedWords.add(PluginStructuredLyricWord(startMs = wStart, endMs = wEnd, text = wText))
                    }
                }
                val explicitText = obj.str("text").orEmpty()
                val effectiveText = explicitText.ifEmpty { parsedWords.joinToString("") { it.text } }
                if (effectiveText.isBlank() && parsedWords.isEmpty()) continue
                val endMs = (
                    obj.long("endMs")
                        ?: obj.long("end")
                        ?: obj.long("duration")?.let { startMs + it }
                        ?: parsedWords.lastOrNull()?.endMs
                        ?: startMs
                    ).coerceAtLeast(startMs)
                val translation = (obj.str("translation") ?: obj.str("tlyric"))?.takeIf { it.isNotBlank() }
                out.add(
                    PluginStructuredLyricLine(
                        startMs = startMs,
                        endMs = endMs,
                        text = effectiveText,
                        translation = translation,
                        words = parsedWords,
                    ),
                )
            }
            return out
        }
    }
}
