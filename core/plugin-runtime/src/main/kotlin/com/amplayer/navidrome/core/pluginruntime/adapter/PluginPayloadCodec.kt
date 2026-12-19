package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.Song
import java.security.MessageDigest
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * Lossless `sourcePayloadJson` round-trip codec, JSON-valid `64 KiB` payload pruner, and shared
 * JSON/URL/locale helpers for plugin adapters.
 */
internal class PluginPayloadCodec(
    private val json: Json,
) {
    fun parsePayloadObject(payloadJson: String?): Map<String, JsonElement> {
        if (payloadJson.isNullOrBlank()) return emptyMap()
        return runCatching { json.parseToJsonElement(payloadJson).jsonObject }.getOrDefault(emptyMap())
    }

    fun mergePayloadJson(raw: JsonObject, fallbackPayloadJson: String?): String {
        val fallbackMap = parsePayloadObject(fallbackPayloadJson)
        if (fallbackMap.isEmpty()) return encodePayloadSafely(raw)
        val merged = LinkedHashMap<String, JsonElement>(fallbackMap.size + raw.size)
        merged.putAll(fallbackMap)
        for ((key, value) in raw) {
            if (value !is JsonNull) {
                merged[key] = value
            }
        }
        return encodePayloadSafely(JsonObject(merged))
    }

    fun encodePayloadSafely(raw: JsonObject): String {
        val direct = json.encodeToString(JsonObject.serializer(), raw)
        if (direct.length <= MAX_SOURCE_PAYLOAD_CHARS) return direct

        // 1. Strip bulky nested track lists (> 16 items) while keeping scalars and small objects.
        val working = LinkedHashMap<String, JsonElement>(raw.size)
        for ((key, value) in raw) {
            if (value !is JsonArray || value.size <= 16) {
                working[key] = value
            }
        }
        var encoded = json.encodeToString(JsonObject.serializer(), JsonObject(working))
        if (encoded.length <= MAX_SOURCE_PAYLOAD_CHARS) return encoded

        // 2. Truncate oversized non-essential string fields in-place as valid JSON strings.
        var truncatedStrings = false
        for (key in working.keys.toList()) {
            if (key in PROTECTED_PAYLOAD_KEYS) continue
            val prim = working[key] as? JsonPrimitive ?: continue
            if (prim.isString && prim.content.length > TRUNCATED_NON_ESSENTIAL_STRING_CHARS) {
                working[key] = JsonPrimitive(prim.content.take(TRUNCATED_NON_ESSENTIAL_STRING_CHARS))
                truncatedStrings = true
            }
        }
        if (truncatedStrings) {
            encoded = json.encodeToString(JsonObject.serializer(), JsonObject(working))
            if (encoded.length <= MAX_SOURCE_PAYLOAD_CHARS) return encoded
        }

        // 3. Iteratively drop non-protected keys from largest to smallest while strictly keeping
        // valid JSON syntax and all identity/routing/podcast keys.
        val removableBySizeDesc = working.entries
            .filter { (key, _) -> key !in PROTECTED_PAYLOAD_KEYS }
            .map { (key, value) ->
                val approxChars = json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(key)).length +
                    json.encodeToString(JsonElement.serializer(), value).length + 2
                key to approxChars
            }
            .sortedByDescending { it.second }

        var estimatedLength = encoded.length
        for ((key, approxChars) in removableBySizeDesc) {
            if (estimatedLength <= MAX_SOURCE_PAYLOAD_CHARS) break
            working.remove(key)
            estimatedLength -= approxChars
        }
        encoded = json.encodeToString(JsonObject.serializer(), JsonObject(working))
        if (encoded.length <= MAX_SOURCE_PAYLOAD_CHARS) return encoded

        for ((key, _) in removableBySizeDesc) {
            if (!working.containsKey(key)) continue
            working.remove(key)
            encoded = json.encodeToString(JsonObject.serializer(), JsonObject(working))
            if (encoded.length <= MAX_SOURCE_PAYLOAD_CHARS) return encoded
        }

        // 4. Pathological fallback: clamp oversized protected values while keeping valid JSON syntax.
        for (cap in intArrayOf(2_048, 256)) {
            for (key in working.keys.toList()) {
                val value = working[key] ?: continue
                val prim = value as? JsonPrimitive
                working[key] = if (prim != null && prim.isString) {
                    if (prim.content.length > cap) JsonPrimitive(prim.content.take(cap)) else prim
                } else if (prim != null) {
                    prim
                } else {
                    val str = json.encodeToString(JsonElement.serializer(), value)
                    if (str.length > cap) JsonPrimitive(str.take(cap)) else value
                }
            }
            encoded = json.encodeToString(JsonObject.serializer(), JsonObject(working))
            if (encoded.length <= MAX_SOURCE_PAYLOAD_CHARS) return encoded
        }
        return "{}"
    }

    fun restoreSongPayload(song: Song): JsonObject {
        val base = parsePayloadObject(song.sourcePayloadJson)
        val merged = LinkedHashMap<String, JsonElement>(base)
        merged.putIfAbsent("id", JsonPrimitive(song.id))
        merged.putIfAbsent("title", JsonPrimitive(song.title))
        merged.putIfAbsent("artist", JsonPrimitive(song.displayArtist))
        song.albumTitle?.let { merged.putIfAbsent("album", JsonPrimitive(it)) }
        song.albumId?.let { merged.putIfAbsent("albumId", JsonPrimitive(it)) }
        song.artistId?.let { merged.putIfAbsent("artistId", JsonPrimitive(it)) }
        song.coverArtId?.let { merged.putIfAbsent("artwork", JsonPrimitive(it)) }
        if (song.durationMs > 0L) {
            merged.putIfAbsent("duration", JsonPrimitive(song.durationMs / 1_000.0))
        }
        song.userRating?.let { merged.putIfAbsent("userRating", JsonPrimitive(it)) }
        return JsonObject(merged)
    }

    fun restoreAlbumPayload(album: Album): JsonObject {
        val base = parsePayloadObject(album.sourcePayloadJson)
        val merged = LinkedHashMap<String, JsonElement>(base)
        merged.putIfAbsent("id", JsonPrimitive(album.id))
        merged.putIfAbsent("title", JsonPrimitive(album.title))
        merged.putIfAbsent("artist", JsonPrimitive(album.displayArtist))
        album.coverArtId?.let { merged.putIfAbsent("artwork", JsonPrimitive(it)) }
        return JsonObject(merged)
    }

    fun restoreArtistPayload(artist: Artist): JsonObject {
        val base = parsePayloadObject(artist.sourcePayloadJson)
        val merged = LinkedHashMap<String, JsonElement>(base)
        merged.putIfAbsent("id", JsonPrimitive(artist.id))
        merged.putIfAbsent("name", JsonPrimitive(artist.name))
        artist.coverArtId?.let { merged.putIfAbsent("avatar", JsonPrimitive(it)) }
        return JsonObject(merged)
    }

    fun restorePlaylistPayload(playlist: Playlist): JsonObject {
        val base = parsePayloadObject(playlist.sourcePayloadJson)
        val merged = LinkedHashMap<String, JsonElement>(base)
        merged.putIfAbsent("id", JsonPrimitive(playlist.id))
        merged.putIfAbsent("title", JsonPrimitive(playlist.name))
        playlist.coverArtId?.let {
            merged.putIfAbsent("coverImg", JsonPrimitive(it))
            merged.putIfAbsent("artwork", JsonPrimitive(it))
        }
        playlist.comment?.let { merged.putIfAbsent("description", JsonPrimitive(it)) }
        return JsonObject(merged)
    }

    fun restorePodcastPayload(podcast: Podcast): JsonObject {
        val base = parsePayloadObject(podcast.sourcePayloadJson)
        val merged = LinkedHashMap<String, JsonElement>(base)
        merged.putIfAbsent("id", JsonPrimitive(podcast.id))
        merged.putIfAbsent("title", JsonPrimitive(podcast.title))
        if (podcast.host.isNotBlank()) merged.putIfAbsent("host", JsonPrimitive(podcast.host))
        podcast.hostId?.let { merged.putIfAbsent("hostId", JsonPrimitive(it)) }
        if (podcast.description.isNotBlank()) merged.putIfAbsent("description", JsonPrimitive(podcast.description))
        if (podcast.category.isNotBlank()) merged.putIfAbsent("category", JsonPrimitive(podcast.category))
        podcast.coverArt?.let { merged.putIfAbsent("artwork", JsonPrimitive(it)) }
        return JsonObject(merged)
    }

    fun restoreCollectionTargetPayload(
        targetId: String,
        targetPayloadJson: String?,
    ): JsonObject {
        val base = parsePayloadObject(targetPayloadJson)
        if (base.isEmpty()) {
            return buildJsonObject { put("id", JsonPrimitive(targetId)) }
        }
        val merged = LinkedHashMap<String, JsonElement>(base)
        merged.putIfAbsent("id", JsonPrimitive(targetId))
        return JsonObject(merged)
    }

    companion object {
        const val MAX_SOURCE_PAYLOAD_CHARS: Int = 65_536
        private const val TRUNCATED_NON_ESSENTIAL_STRING_CHARS: Int = 4_096
        val PROTECTED_PAYLOAD_KEYS: Set<String> = setOf(
            "__weiloxMediaType",
            "mediaType",
            "episodeId",
            "podcastId",
            "podcastTitle",
            "id",
            "songmid",
            "hash",
            "copyrightId",
            "mediaKey",
            "lxSource",
            "source",
            "platform",
            "shareUrl",
            "webUrl",
            "externalUrl",
            "shareLink",
        )

        fun currentHostLanguageTag(locale: Locale = Locale.getDefault()): String {
            val lang = locale.language.lowercase(Locale.ROOT)
            val country = locale.country.uppercase(Locale.ROOT)
            return when {
                lang == "zh" && (country == "TW" || country == "HK" || country == "MO") -> "zh-TW"
                lang == "zh" -> "zh-CN"
                lang == "en" -> "en"
                lang.isNotEmpty() && country.isNotEmpty() -> "$lang-$country"
                lang.isNotEmpty() -> lang
                else -> "en"
            }
        }

        private val NON_ASCII_SLUG_REGEX = Regex("[^a-z0-9]+")
        private const val LOWER_HEX_DIGITS = "0123456789abcdef"

        fun buildDeterministicPluginId(prefix: String, rawName: String): String {
            val normalized = rawName.trim().lowercase(Locale.ROOT)
            val asciiSlug = normalized
                .replace(NON_ASCII_SLUG_REGEX, "_")
                .trim('_')
                .take(24)
            return if (asciiSlug.length >= 3) {
                "${prefix}_$asciiSlug"
            } else {
                "${prefix}_${sha256Hex(normalized).take(12)}"
            }
        }

        fun sha256Hex(text: String): String = sha256BytesHex(text.toByteArray(Charsets.UTF_8))

        fun sha256BytesHex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val out = CharArray(digest.size * 2)
            for (i in digest.indices) {
                val v = digest[i].toInt() and 0xff
                out[i * 2] = LOWER_HEX_DIGITS[v ushr 4]
                out[i * 2 + 1] = LOWER_HEX_DIGITS[v and 0x0f]
            }
            return String(out)
        }

        fun encodeLocalesJson(locales: Map<String, Map<String, String>>): String? {
            if (locales.isEmpty()) return null
            val root = buildJsonObject {
                for ((lang, dict) in locales) {
                    put(
                        lang,
                        buildJsonObject {
                            for ((k, v) in dict) {
                                put(k, JsonPrimitive(v))
                            }
                        },
                    )
                }
            }
            return Json.encodeToString(JsonObject.serializer(), root)
        }

        fun translateWithLocales(
            raw: String?,
            locales: Map<String, Map<String, String>>,
            language: String,
        ): String? {
            val text = raw?.takeIf { it.isNotEmpty() } ?: return null
            val hasExplicitPrefix = text.startsWith(I18N_KEY_PREFIX)
            val lookupKey = if (hasExplicitPrefix) text.removePrefix(I18N_KEY_PREFIX) else text
            if (locales.isEmpty()) return lookupKey
            val selected = findLocaleDictionary(locales, language)
            val directHit = selected?.get(lookupKey) ?: selected?.get(text)
            if (directHit != null) return directHit
            if (hasExplicitPrefix) {
                val enDict = findLocaleDictionary(locales, "en")
                val enHit = enDict?.get(lookupKey) ?: enDict?.get(text)
                if (enHit != null) return enHit
            }
            return lookupKey
        }

        private fun findLocaleDictionary(
            locales: Map<String, Map<String, String>>,
            language: String,
        ): Map<String, String>? {
            val normTarget = normalizeLocaleTag(language).lowercase(Locale.ROOT)
            val baseTarget = normTarget.substringBefore('-')
            var prefixMatch: Map<String, String>? = null
            for ((lang, dict) in locales) {
                val normKey = lang.trim().lowercase(Locale.ROOT).replace('_', '-')
                if (normKey == normTarget) {
                    return dict
                }
                if (normKey == baseTarget || normKey.substringBefore('-') == baseTarget) {
                    if (prefixMatch == null) prefixMatch = dict
                }
            }
            return prefixMatch
        }

        private const val I18N_KEY_PREFIX: String = "@i18n:"

        private fun normalizeLocaleTag(raw: String): String {
            val s = raw.trim().replace('_', '-')
            if (s.isEmpty()) return "en"
            val lower = s.lowercase(Locale.ROOT)
            return when {
                lower == "zh" || lower.startsWith("zh-") -> {
                    if ("tw" in lower || "hk" in lower || "hant" in lower) "zh-TW" else "zh-CN"
                }
                lower == "en" || lower.startsWith("en-") -> "en"
                else -> s
            }
        }

        fun normalizeHttpUrl(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return when {
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
                trimmed.startsWith("http://", ignoreCase = true) -> trimmed
                trimmed.startsWith("//") -> "https:$trimmed"
                else -> null
            }
        }

        fun parseStringMap(obj: JsonObject?): Map<String, String> {
            if (obj == null) return emptyMap()
            val out = LinkedHashMap<String, String>()
            for ((k, v) in obj) {
                val prim = v as? JsonPrimitive ?: continue
                prim.contentOrNull?.let { out[k] = it }
            }
            return out
        }
    }
}

internal fun JsonObject.str(key: String): String? {
    val elem = this[key] ?: return null
    if (elem is JsonNull) return null
    val prim = elem as? JsonPrimitive ?: return null
    return prim.contentOrNull?.takeIf { it != "null" && it != "undefined" }
}

internal fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.intOrNull ?: (this[key] as? JsonPrimitive)?.doubleOrNull?.toInt()

internal fun JsonObject.long(key: String): Long? =
    (this[key] as? JsonPrimitive)?.longOrNull ?: (this[key] as? JsonPrimitive)?.doubleOrNull?.toLong()

internal fun JsonObject.double(key: String): Double? =
    (this[key] as? JsonPrimitive)?.doubleOrNull

internal fun JsonObject.bool(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.strList(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }.orEmpty()
