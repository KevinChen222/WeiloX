package com.amplayer.navidrome.core.model

import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Pure-JVM sanitizer for plugin `sourcePayloadJson` strings persisted in disk snapshots and Room
 * song/collection stubs.
 *
 * Guarantees:
 * 1. Strips ephemeral playback URLs (`url`, `playUrl`, `streamUrl`, `audioUrl`, `mediaUrl`, `rawUrl`)
 *    and credential/header fields (`*cookie*`, `*token*`, `*secret*`, `*password*`, `*apikey*`,
 *    `*api_key*`, `authorization`, `headers`, `userVariables`) across both top-level and nested JSON objects.
 * 2. Always preserves essential identity, podcast, and routing keys (`__weiloxMediaType`,
 *    `mediaType`, `episodeId`, `podcastId`, `podcastTitle`, `id`, `mediaKey`, `lxSource`, `source`,
 *    `platform`, and common provider track identifiers).
 * 3. Prunes oversized arrays and non-essential strings so the output never slices mid-JSON and is
 *    strictly valid compact JSON with length `<= maxChars`.
 */
object PluginPayloadSanitizer {

    const val DEFAULT_MAX_CHARS: Int = 16_384
    const val DEFAULT_MAX_ARRAY_ELEMENTS: Int = 16
    private const val MIN_TRUNCATED_DESCRIPTION_CHARS: Int = 48

    private val parserJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val compactJson = Json {
        explicitNulls = true
        prettyPrint = false
    }

    private val FORBIDDEN_EXACT_KEYS: Set<String> = setOf(
        "url",
        "rawurl",
        "streamurl",
        "mediaurl",
        "playurl",
        "audiourl",
        "headers",
        "authorization",
        "cookie",
        "cookies",
        "token",
        "accesstoken",
        "refreshtoken",
        "password",
        "secret",
        "apikey",
        "api_key",
        "uservariables",
    )

    private val FORBIDDEN_SUBSTRINGS: List<String> = listOf(
        "cookie",
        "token",
        "secret",
        "password",
        "authorization",
        "apikey",
        "api_key",
    )

    private val FORBIDDEN_SUFFIXES: List<String> = listOf(
        "streamurl",
        "playurl",
        "mediaurl",
        "audiourl",
        "rawurl",
    )

    private val PROTECTED_KEYS: Set<String> = setOf(
        "__weiloxmediatype",
        "mediatype",
        "episodeid",
        "podcastid",
        "podcasttitle",
        "podcastname",
        "id",
        "mediakey",
        "lxsource",
        "source",
        "platform",
        "songmid",
        "mid",
        "bvid",
        "cid",
        "hash",
        "strmediamid",
        "media_mid",
        "copyrightid",
        "qualities",
        "publishedatepochms",
        "publishedat",
        "episodenumber",
        "serialnum",
        "playcount",
    )

    private val TRUNCATABLE_TEXT_KEYS: Set<String> = setOf(
        "episodedescription",
        "description",
        "subtitle",
        "comment",
        "intro",
        "summary",
    )

    fun sanitize(
        raw: String?,
        maxChars: Int = DEFAULT_MAX_CHARS,
        maxArrayElements: Int = DEFAULT_MAX_ARRAY_ELEMENTS,
    ): String? {
        if (raw.isNullOrBlank() || maxChars <= 2) return null
        val parsed = runCatching { parserJson.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
        val sanitizedMap = sanitizeObjectToMap(parsed, maxArrayElements = maxArrayElements, isRoot = true)
        if (sanitizedMap.isEmpty()) return null

        var encoded = compactJson.encodeToString(JsonObject.serializer(), JsonObject(sanitizedMap))
        if (encoded.length <= maxChars) return encoded

        // Phase 1: Drop non-protected nested objects and arrays (largest serialized representation first).
        val complexNonProtectedKeys = sanitizedMap.entries
            .filter { (k, v) -> !isProtectedKey(k) && (v is JsonObject || v is JsonArray) }
            .sortedByDescending { (k, v) ->
                k.length + compactJson.encodeToString(JsonElement.serializer(), v).length
            }
            .map { it.key }
        for (key in complexNonProtectedKeys) {
            sanitizedMap.remove(key)
            if (sanitizedMap.isEmpty()) return null
            encoded = compactJson.encodeToString(JsonObject.serializer(), JsonObject(sanitizedMap))
            if (encoded.length <= maxChars) return encoded
        }

        // Phase 2: Prune or truncate oversized non-protected strings (largest first).
        val stringNonProtectedKeys = sanitizedMap.entries
            .filter { (k, v) -> !isProtectedKey(k) && v is JsonPrimitive && v.isString }
            .sortedByDescending { (k, v) -> k.length + (v as JsonPrimitive).content.length }
            .map { it.key }
        for (key in stringNonProtectedKeys) {
            val lower = normalizeKey(key)
            val currentPrim = sanitizedMap[key] as? JsonPrimitive
            if (lower in TRUNCATABLE_TEXT_KEYS && currentPrim != null && currentPrim.isString) {
                val withoutField = LinkedHashMap(sanitizedMap).apply { remove(key) }
                val baseLen = if (withoutField.isEmpty()) {
                    2
                } else {
                    compactJson.encodeToString(JsonObject.serializer(), JsonObject(withoutField)).length
                }
                // Reserve room for `,"key":"…"` plus potential JSON escapes.
                val availableContentBudget = maxChars - baseLen - key.length - 12
                if (availableContentBudget >= MIN_TRUNCATED_DESCRIPTION_CHARS) {
                    val truncated = truncateToFitBudget(
                        baseMap = withoutField,
                        key = key,
                        original = currentPrim.content,
                        initialChars = availableContentBudget,
                        maxChars = maxChars,
                    )
                    if (truncated != null) {
                        return truncated
                    }
                }
            }
            sanitizedMap.remove(key)
            if (sanitizedMap.isEmpty()) return null
            encoded = compactJson.encodeToString(JsonObject.serializer(), JsonObject(sanitizedMap))
            if (encoded.length <= maxChars) return encoded
        }

        // Phase 3: Drop remaining non-protected primitive fields (booleans/numbers/nulls).
        val remainingNonProtected = sanitizedMap.keys.filter { !isProtectedKey(it) }
        for (key in remainingNonProtected) {
            sanitizedMap.remove(key)
            if (sanitizedMap.isEmpty()) return null
            encoded = compactJson.encodeToString(JsonObject.serializer(), JsonObject(sanitizedMap))
            if (encoded.length <= maxChars) return encoded
        }

        return if (sanitizedMap.isNotEmpty() && encoded.length <= maxChars) encoded else null
    }

    /**
     * Returns a copy of this [Song] with [Song.sourcePayloadJson] sanitized when belonging to a
     * plugin source; leaves non-plugin songs untouched.
     */
    fun sanitizePluginSongStub(song: Song, maxChars: Int = DEFAULT_MAX_CHARS): Song {
        if (!song.serverId.isPluginId || song.sourcePayloadJson == null) return song
        val sanitized = sanitize(song.sourcePayloadJson, maxChars = maxChars)
        return if (sanitized == song.sourcePayloadJson) song else song.copy(sourcePayloadJson = sanitized)
    }

    private fun truncateToFitBudget(
        baseMap: LinkedHashMap<String, JsonElement>,
        key: String,
        original: String,
        initialChars: Int,
        maxChars: Int,
    ): String? {
        var candidateLen = minOf(original.length, initialChars)
        while (candidateLen >= MIN_TRUNCATED_DESCRIPTION_CHARS) {
            val snippet = if (candidateLen < original.length) {
                original.substring(0, candidateLen) + "…"
            } else {
                original
            }
            val candidateMap = LinkedHashMap(baseMap)
            candidateMap[key] = JsonPrimitive(snippet)
            val candidateJson = compactJson.encodeToString(JsonObject.serializer(), JsonObject(candidateMap))
            if (candidateJson.length <= maxChars) {
                return candidateJson
            }
            val overshoot = (candidateJson.length - maxChars).coerceAtLeast(16)
            candidateLen -= overshoot
        }
        return null
    }

    private fun sanitizeObjectToMap(
        obj: JsonObject,
        maxArrayElements: Int,
        isRoot: Boolean,
    ): LinkedHashMap<String, JsonElement> {
        val result = LinkedHashMap<String, JsonElement>(obj.size)
        for ((key, value) in obj) {
            val lower = normalizeKey(key)
            if (isForbiddenKey(lower)) continue
            val protectedKey = isRoot && lower in PROTECTED_KEYS
            when (value) {
                is JsonArray -> {
                    if (value.size > maxArrayElements && !protectedKey) continue
                    val boundedItems = if (value.size > maxArrayElements) {
                        value.take(maxArrayElements)
                    } else {
                        value
                    }
                    val sanitizedElements = boundedItems.mapNotNull { elem ->
                        sanitizeElement(elem, maxArrayElements)
                    }
                    result[key] = JsonArray(sanitizedElements)
                }
                is JsonObject -> {
                    val nested = sanitizeObjectToMap(value, maxArrayElements = maxArrayElements, isRoot = false)
                    if (nested.isNotEmpty() || protectedKey) {
                        result[key] = JsonObject(nested)
                    }
                }
                else -> result[key] = value
            }
        }
        return result
    }

    private fun sanitizeElement(
        element: JsonElement,
        maxArrayElements: Int,
    ): JsonElement? = when (element) {
        is JsonObject -> {
            val nested = sanitizeObjectToMap(element, maxArrayElements = maxArrayElements, isRoot = false)
            if (nested.isEmpty()) null else JsonObject(nested)
        }
        is JsonArray -> {
            if (element.size > maxArrayElements) {
                null
            } else {
                JsonArray(element.mapNotNull { sanitizeElement(it, maxArrayElements) })
            }
        }
        else -> element
    }

    private fun normalizeKey(key: String): String = key.trim().lowercase(Locale.ROOT)

    private fun isProtectedKey(key: String): Boolean = normalizeKey(key) in PROTECTED_KEYS

    internal fun isForbiddenKey(lowerKey: String): Boolean {
        if (lowerKey in FORBIDDEN_EXACT_KEYS) return true
        if (FORBIDDEN_SUBSTRINGS.any { lowerKey.contains(it) }) return true
        if (FORBIDDEN_SUFFIXES.any { lowerKey.endsWith(it) }) return true
        return false
    }
}
