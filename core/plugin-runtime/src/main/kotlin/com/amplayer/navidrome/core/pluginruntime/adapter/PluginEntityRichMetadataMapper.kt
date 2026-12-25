package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ReplayGainInfo
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.roundToLong
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Shared extraction helpers for opaque `coverArtId` resolution and optional rich audio/catalog
 * metadata mapped by [PluginEntityMapper].
 */
internal object PluginEntityRichMetadataMapper {

    private const val MAX_OPAQUE_COVER_ART_ID_LENGTH: Int = 512
    private const val DURATION_MS_THRESHOLD_SEC: Double = 36_000.0
    private const val PLAYLIST_DURATION_MS_THRESHOLD_SEC: Double = 86_400.0
    private val DEFAULT_MEDIA_ARTWORK_KEYS = arrayOf("artwork", "coverImg", "picUrl")
    private val ARTIST_ARTWORK_KEYS = arrayOf("avatar", "artwork", "picUrl", "coverImg")
    private val PLAYLIST_ARTWORK_KEYS = arrayOf("coverImg", "artwork", "picUrl")

    fun resolveMediaCoverArtId(raw: JsonObject, allowOpaqueCoverArtId: Boolean): String? =
        resolveCoverArtId(raw, allowOpaqueCoverArtId, DEFAULT_MEDIA_ARTWORK_KEYS)

    fun resolveArtistCoverArtId(raw: JsonObject, allowOpaqueCoverArtId: Boolean): String? =
        resolveCoverArtId(raw, allowOpaqueCoverArtId, ARTIST_ARTWORK_KEYS)

    fun resolvePlaylistCoverArtId(raw: JsonObject, allowOpaqueCoverArtId: Boolean): String? =
        resolveCoverArtId(raw, allowOpaqueCoverArtId, PLAYLIST_ARTWORK_KEYS)

    fun resolveCoverArtId(
        raw: JsonObject,
        allowOpaqueCoverArtId: Boolean,
        fallbackKeys: Array<String> = DEFAULT_MEDIA_ARTWORK_KEYS,
    ): String? {
        val explicitId = raw.str("coverArtId") ?: raw.str("coverArt")
        if (explicitId != null) {
            if (allowOpaqueCoverArtId && isSafeOpaqueId(explicitId, allowWhitespace = false)) {
                return explicitId.trim()
            }
            PluginPayloadCodec.normalizeHttpUrl(explicitId)?.let { return it }
        }
        for (key in fallbackKeys) {
            PluginPayloadCodec.normalizeHttpUrl(raw.str(key))?.let { return it }
        }
        if (allowOpaqueCoverArtId) {
            for (key in fallbackKeys) {
                val candidate = raw.str(key)
                if (candidate != null && isSafeOpaqueId(candidate, allowWhitespace = false)) {
                    return candidate.trim()
                }
            }
        }
        return null
    }

    fun isSafeOpaqueId(raw: String, allowWhitespace: Boolean = false): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_OPAQUE_COVER_ART_ID_LENGTH) return false
        for (ch in trimmed) {
            if (ch.isISOControl() || ch == '\r' || ch == '\n') return false
            if (!allowWhitespace && ch.isWhitespace()) return false
        }
        return true
    }

    fun parseArtistRefs(array: JsonArray?): List<ArtistRef> {
        if (array == null || array.isEmpty()) return emptyList()
        val seenIds = HashSet<String>()
        val out = ArrayList<ArtistRef>(array.size)
        for (elem in array) {
            val obj = elem as? JsonObject ?: continue
            val id = (obj.str("id") ?: obj.str("artistId"))?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val name = (obj.str("name") ?: obj.str("title") ?: obj.str("artist"))?.trim()?.takeIf { it.isNotEmpty() }
                ?: continue
            if (seenIds.add(id)) {
                out.add(ArtistRef(id = id, name = name))
            }
        }
        return out
    }

    fun parseStringList(element: JsonElement?): ImmutableList<String> {
        if (element == null || element is JsonNull) return persistentListOf()
        val seen = LinkedHashSet<String>()
        when (element) {
            is JsonArray -> {
                for (item in element) {
                    val value = when (item) {
                        is JsonPrimitive -> item.contentOrNull
                        is JsonObject -> item.str("name") ?: item.str("value") ?: item.str("title")
                        else -> null
                    }?.trim()?.takeIf { it.isNotEmpty() }
                    if (value != null) seen.add(value)
                }
            }
            is JsonPrimitive -> {
                element.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" }?.let(seen::add)
            }
            else -> Unit
        }
        return if (seen.isEmpty()) persistentListOf() else seen.toImmutableList()
    }

    fun parseGenres(raw: JsonObject): ImmutableList<String> {
        val list = parseStringList(raw["genres"])
        if (list.isNotEmpty()) return list
        val single = raw.str("genre")?.trim()?.takeIf { it.isNotEmpty() }
        return if (single != null) persistentListOf(single) else persistentListOf()
    }

    fun parseReplayGain(element: JsonElement?): ReplayGainInfo? {
        val obj = element as? JsonObject ?: return null
        val info = ReplayGainInfo(
            trackGainDb = obj.double("trackGainDb") ?: obj.double("trackGain"),
            albumGainDb = obj.double("albumGainDb") ?: obj.double("albumGain"),
            trackPeak = obj.double("trackPeak"),
            albumPeak = obj.double("albumPeak"),
            baseGainDb = obj.double("baseGainDb") ?: obj.double("baseGain"),
            fallbackGainDb = obj.double("fallbackGainDb") ?: obj.double("fallbackGain"),
        )
        return if (info.hasData || info.trackPeak != null || info.albumPeak != null || info.baseGainDb != null) {
            info
        } else {
            null
        }
    }

    fun parseDiscTitles(element: JsonElement?): ImmutableMap<Int, String> {
        if (element == null || element is JsonNull) return persistentMapOf()
        val out = LinkedHashMap<Int, String>()
        when (element) {
            is JsonObject -> {
                for ((k, v) in element) {
                    val discNum = k.trim().toIntOrNull()?.takeIf { it >= 1 } ?: continue
                    val title = (v as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    out[discNum] = title
                }
            }
            is JsonArray -> {
                for (item in element) {
                    val obj = item as? JsonObject ?: continue
                    val discNum = (obj.int("disc") ?: obj.int("discNumber"))?.takeIf { it >= 1 } ?: continue
                    val title = (obj.str("title") ?: obj.str("name"))?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    out[discNum] = title
                }
            }
            else -> Unit
        }
        return if (out.isEmpty()) persistentMapOf() else out.toImmutableMap()
    }

    fun parseStarredFlag(raw: JsonObject, fallback: Boolean = false): Boolean {
        raw.bool("isStarred")?.let { return it }
        val starredElem = raw["starred"]
        if (starredElem is JsonPrimitive) {
            starredElem.booleanOrNull?.let { return it }
            val text = starredElem.contentOrNull?.trim()
            if (!text.isNullOrEmpty() && text != "null" && text != "false" && text != "0") return true
        }
        return fallback
    }

    fun parseTimestampMs(raw: JsonObject, vararg keys: String): Long? {
        for (key in keys) {
            val elem = raw[key] ?: continue
            if (elem is JsonNull) continue
            val prim = elem as? JsonPrimitive ?: continue
            if (!prim.isString) {
                val num = prim.longOrNull ?: prim.doubleOrNull?.toLong()
                if (num != null && num > 0L) return num
                continue
            }
            val text = prim.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" } ?: continue
            text.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
            parseIsoTimestampMs(text)?.let { return it }
        }
        return null
    }

    fun parseIsoTimestampMs(raw: String?): Long? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { Instant.parse(trimmed).toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(trimmed).toInstant().toEpochMilli() }
            .recoverCatching { LocalDateTime.parse(trimmed).toInstant(ZoneOffset.UTC).toEpochMilli() }
            .getOrNull()
    }

    fun parseSongDurationMs(raw: JsonObject): Long {
        raw.long("durationMs")?.takeIf { it > 0L }?.let { return it }
        val rawDuration = raw.double("duration")
        return when {
            rawDuration == null || rawDuration <= 0.0 -> 0L
            rawDuration > DURATION_MS_THRESHOLD_SEC -> rawDuration.roundToLong()
            else -> (rawDuration * 1_000.0).roundToLong()
        }.coerceAtLeast(0L)
    }

    fun parseDurationSec(raw: JsonObject, fallback: Int = 0): Int {
        raw.int("durationSec")?.takeIf { it >= 0 }?.let { return it }
        val rawDuration = raw.double("duration") ?: return fallback.coerceAtLeast(0)
        if (rawDuration <= 0.0) return fallback.coerceAtLeast(0)
        return if (rawDuration > PLAYLIST_DURATION_MS_THRESHOLD_SEC) {
            (rawDuration / 1_000.0).toInt().coerceAtLeast(0)
        } else {
            rawDuration.toInt().coerceAtLeast(0)
        }
    }

    fun parseReleaseTypes(element: JsonElement?): ImmutableList<String> {
        val rawValues = when (element) {
            is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull }
            is JsonPrimitive -> if (element.isString) listOfNotNull(element.contentOrNull) else emptyList()
            else -> emptyList()
        }
        if (rawValues.isEmpty()) return persistentListOf()
        val seen = LinkedHashSet<String>(rawValues.size)
        for (raw in rawValues) {
            val normalized = raw.trim().lowercase(Locale.ROOT)
            if (normalized.isNotEmpty()) seen.add(normalized)
        }
        return seen.toImmutableList()
    }
}
