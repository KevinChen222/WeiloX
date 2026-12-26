package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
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
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * Size-bounded compact JSON codec for persisting full [Song] metadata (including pruned
 * `sourcePayloadJson`) and [ScrobbleSourceContext] inside Room `pending_scrobbles`.
 */
object ScrobbleSongSnapshotCodec {
    const val MAX_SNAPSHOT_SOURCE_PAYLOAD_BYTES: Int = 8_192
    const val MAX_SNAPSHOT_TOTAL_BYTES: Int = 12_288
    private const val MAX_SNAPSHOT_GENRES: Int = 8
    private const val TRUNCATED_STRING_CHARS: Int = 512

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val PROTECTED_PAYLOAD_KEYS: Set<String> = setOf(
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

    fun encodeSongSnapshot(
        song: Song,
        maxSourcePayloadBytes: Int = MAX_SNAPSHOT_SOURCE_PAYLOAD_BYTES,
        maxTotalBytes: Int = MAX_SNAPSHOT_TOTAL_BYTES,
    ): String {
        val safePayloadCap = maxSourcePayloadBytes.coerceIn(256, maxTotalBytes)
        val prunedPayload = pruneSourcePayloadJson(song.sourcePayloadJson, safePayloadCap)
        val initial = buildSnapshotJson(song, prunedPayload)
        if (initial.utf8ByteSize() <= maxTotalBytes) return initial

        val tighterCap = (safePayloadCap - (initial.utf8ByteSize() - maxTotalBytes) - 256).coerceAtLeast(0)
        val shrunkPayload = if (tighterCap >= 64) pruneSourcePayloadJson(prunedPayload, tighterCap) else null
        val shrunk = buildSnapshotJson(song, shrunkPayload)
        if (shrunk.utf8ByteSize() <= maxTotalBytes) return shrunk

        return buildSnapshotJson(
            song = song.copy(
                title = song.title.take(256),
                displayArtist = song.displayArtist.take(256),
                albumTitle = song.albumTitle?.take(256),
            ),
            sourcePayloadJson = null,
        )
    }

    fun decodeSongSnapshot(
        serverId: ServerId,
        fallbackSongId: String,
        snapshotJson: String?,
    ): Song {
        if (snapshotJson.isNullOrBlank()) {
            return Song(
                id = fallbackSongId,
                serverId = serverId,
                title = fallbackSongId,
                displayArtist = "",
            )
        }
        val obj = runCatching { json.parseToJsonElement(snapshotJson).jsonObject }.getOrNull()
            ?: return Song(
                id = fallbackSongId,
                serverId = serverId,
                title = fallbackSongId,
                displayArtist = "",
            )
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: fallbackSongId
        val title = obj.str("title")?.takeIf { it.isNotBlank() } ?: id
        val displayArtist = obj.str("displayArtist").orEmpty()
        val genres = (obj["genres"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
            ?.take(MAX_SNAPSHOT_GENRES)
            .orEmpty()
            .toImmutableList()
        return Song(
            id = id,
            serverId = serverId,
            title = title,
            albumId = obj.str("albumId"),
            albumTitle = obj.str("albumTitle"),
            displayArtist = displayArtist,
            artistId = obj.str("artistId"),
            trackNumber = obj.int("trackNumber"),
            discNumber = (obj.int("discNumber") ?: 1).coerceAtLeast(1),
            durationMs = (obj.long("durationMs") ?: 0L).coerceAtLeast(0L),
            year = obj.int("year"),
            genres = genres,
            coverArtId = obj.str("coverArtId"),
            userRating = obj.int("userRating")?.takeIf { it in 1..5 },
            musicBrainzId = obj.str("musicBrainzId"),
            sourcePayloadJson = obj.str("sourcePayloadJson"),
        )
    }

    fun encodeSourceContext(context: ScrobbleSourceContext?): String? {
        if (context == null) return null
        val obj = buildJsonObject {
            put("type", JsonPrimitive(context.type.wireKey))
            context.sourceId?.trim()?.takeIf { it.isNotEmpty() }?.let {
                put("sourceId", JsonPrimitive(it.take(256)))
            }
            context.title?.trim()?.takeIf { it.isNotEmpty() }?.let {
                put("title", JsonPrimitive(it.take(256)))
            }
        }
        return json.encodeToString(JsonObject.serializer(), obj)
    }

    fun decodeSourceContext(rawJson: String?): ScrobbleSourceContext? {
        if (rawJson.isNullOrBlank()) return null
        val obj = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val type = ScrobbleSourceType.fromWireKey(obj.str("type")) ?: return null
        return ScrobbleSourceContext(
            type = type,
            sourceId = obj.str("sourceId")?.trim()?.takeIf { it.isNotEmpty() },
            title = obj.str("title")?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    fun pruneSourcePayloadJson(rawJson: String?, maxBytes: Int = MAX_SNAPSHOT_SOURCE_PAYLOAD_BYTES): String? {
        val trimmed = rawJson?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (maxBytes <= 2) return null
        if (trimmed.utf8ByteSize() <= maxBytes) return trimmed

        val parsed = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: return null
        val working = LinkedHashMap<String, JsonElement>(parsed.size)
        for ((key, value) in parsed) {
            if (value !is JsonArray || value.size <= 8 || key in PROTECTED_PAYLOAD_KEYS) {
                working[key] = value
            }
        }
        var encoded = json.encodeToString(JsonObject.serializer(), JsonObject(working))
        if (encoded.utf8ByteSize() <= maxBytes) return encoded

        for (key in working.keys.toList()) {
            if (key in PROTECTED_PAYLOAD_KEYS) continue
            val prim = working[key] as? JsonPrimitive ?: continue
            if (prim.isString && prim.content.length > TRUNCATED_STRING_CHARS) {
                working[key] = JsonPrimitive(prim.content.take(TRUNCATED_STRING_CHARS))
            }
        }
        encoded = json.encodeToString(JsonObject.serializer(), JsonObject(working))
        if (encoded.utf8ByteSize() <= maxBytes) return encoded

        val removableBySizeDesc = working.entries
            .filter { (key, _) -> key !in PROTECTED_PAYLOAD_KEYS }
            .sortedByDescending { (key, value) ->
                key.utf8ByteSize() + json.encodeToString(JsonElement.serializer(), value).utf8ByteSize()
            }
            .map { it.key }
        for (key in removableBySizeDesc) {
            working.remove(key)
            encoded = json.encodeToString(JsonObject.serializer(), JsonObject(working))
            if (encoded.utf8ByteSize() <= maxBytes) return encoded
        }

        for (cap in intArrayOf(512, 128, 32)) {
            for (key in working.keys.toList()) {
                val value = working[key] ?: continue
                val prim = value as? JsonPrimitive
                if (prim != null && prim.isString && prim.content.length > cap) {
                    working[key] = JsonPrimitive(prim.content.take(cap))
                } else if (prim == null) {
                    val str = json.encodeToString(JsonElement.serializer(), value)
                    if (str.length > cap) working[key] = JsonPrimitive(str.take(cap))
                }
            }
            encoded = json.encodeToString(JsonObject.serializer(), JsonObject(working))
            if (encoded.utf8ByteSize() <= maxBytes) return encoded
        }
        return null
    }

    private fun buildSnapshotJson(song: Song, sourcePayloadJson: String?): String {
        val obj = buildJsonObject {
            put("id", JsonPrimitive(song.id))
            put("title", JsonPrimitive(song.title))
            put("displayArtist", JsonPrimitive(song.displayArtist))
            song.artistId?.takeIf { it.isNotBlank() }?.let { put("artistId", JsonPrimitive(it)) }
            song.albumId?.takeIf { it.isNotBlank() }?.let { put("albumId", JsonPrimitive(it)) }
            song.albumTitle?.takeIf { it.isNotBlank() }?.let { put("albumTitle", JsonPrimitive(it)) }
            song.coverArtId?.takeIf { it.isNotBlank() }?.let { put("coverArtId", JsonPrimitive(it)) }
            if (song.durationMs > 0L) put("durationMs", JsonPrimitive(song.durationMs))
            song.trackNumber?.let { put("trackNumber", JsonPrimitive(it)) }
            if (song.discNumber != 1) put("discNumber", JsonPrimitive(song.discNumber))
            song.year?.let { put("year", JsonPrimitive(it)) }
            if (song.genres.isNotEmpty()) {
                put(
                    "genres",
                    buildJsonArray {
                        song.genres.take(MAX_SNAPSHOT_GENRES).forEach { add(JsonPrimitive(it)) }
                    },
                )
            }
            song.userRating?.let { put("userRating", JsonPrimitive(it)) }
            song.musicBrainzId?.takeIf { it.isNotBlank() }?.let { put("musicBrainzId", JsonPrimitive(it)) }
            sourcePayloadJson?.takeIf { it.isNotBlank() }?.let { put("sourcePayloadJson", JsonPrimitive(it)) }
        }
        return json.encodeToString(JsonObject.serializer(), obj)
    }

    private fun String.utf8ByteSize(): Int = toByteArray(Charsets.UTF_8).size

    private fun JsonObject.str(key: String): String? {
        val elem = this[key] ?: return null
        if (elem is JsonNull) return null
        return (elem as? JsonPrimitive)?.contentOrNull
    }

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull
}
