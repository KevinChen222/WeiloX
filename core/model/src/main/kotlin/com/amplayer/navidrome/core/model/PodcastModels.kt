package com.amplayer.navidrome.core.model

import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

const val PODCAST_EPISODE_MEDIA_TYPE: String = "podcast_episode"
const val PODCAST_EPISODE_ID_PREFIX: String = "ep_"

private const val MAX_VALID_EPISODE_NUMBER: Int = 1_000_000_000

private val podcastMetaJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

/**
 * Immutable domain model for a Podcast / Audio Show returned by a pluggable source.
 *
 * Covered by `compose_stability_config.conf` (`com.amplayer.navidrome.core.model.*`) as immutable.
 */
data class Podcast(
    val id: String,
    val title: String,
    val host: String = "",
    val hostId: String? = null,
    val description: String = "",
    val category: String = "",
    val coverArt: String? = null,
    val episodeCount: Int = 0,
    val subscriberCount: Long = 0L,
    val playCount: Long = 0L,
    val latestEpisodeTimeMs: Long? = null,
    val subscribed: Boolean = false,
    val sourcePayloadJson: String? = null,
    val serverId: ServerId? = null,
) {
    init {
        require(id.isNotBlank()) { "Podcast id must not be blank" }
        require(title.isNotBlank()) { "Podcast title must not be blank" }
        require(episodeCount >= 0) { "Podcast episodeCount must be >= 0" }
        require(subscriberCount >= 0L) { "Podcast subscriberCount must be >= 0" }
        require(playCount >= 0L) { "Podcast playCount must be >= 0" }
    }
}

/**
 * Ordering preference when listing episodes of a [Podcast].
 */
enum class PodcastEpisodeSortOrder(val wireValue: String) {
    NEWEST_FIRST("newest"),
    OLDEST_FIRST("oldest"),
    ;

    companion object {
        fun fromWireValue(raw: String?): PodcastEpisodeSortOrder {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)
            return entries.firstOrNull { it.wireValue == cleaned } ?: NEWEST_FIRST
        }
    }
}

/**
 * Structured podcast episode metadata extracted from [Song.sourcePayloadJson] without requiring
 * any Room database schema changes.
 */
data class PodcastEpisodeMeta(
    val podcastId: String,
    val podcastTitle: String,
    val episodeId: String,
    val episodeDescription: String = "",
    val publishedAtEpochMs: Long? = null,
    val episodeNumber: Int? = null,
    val playCount: Long? = null,
)

/**
 * Parses podcast episode metadata from [Song.sourcePayloadJson] when this song represents a
 * podcast episode (`"__weiloxMediaType": "podcast_episode"` or `"mediaType": "podcast_episode"`).
 *
 * Memoized per [Song] instance so hot-path checks across playback, crossfade policy, and UI parse
 * JSON at most once per instance. Returns `null` safely for regular music tracks or malformed payloads.
 */
val Song.podcastEpisodeMeta: PodcastEpisodeMeta?
    get() = memoizedPodcastEpisodeMeta

/**
 * `true` when this [Song] represents a podcast episode rather than a standard music track.
 */
val Song.isPodcastEpisode: Boolean
    get() = memoizedPodcastEpisodeMeta != null

@JvmSynthetic
internal var onPodcastJsonParseForTest: (() -> Unit)? = null

internal fun parsePodcastEpisodeMeta(
    sourcePayloadJson: String?,
    albumId: String?,
    albumTitle: String?,
    songId: String,
): PodcastEpisodeMeta? {
    val raw = sourcePayloadJson?.takeIf { it.isNotBlank() } ?: return null
    // Fast path avoids JSON parsing for regular music tracks without unicode escapes.
    if (!raw.contains(PODCAST_EPISODE_MEDIA_TYPE, ignoreCase = true) && !raw.contains("\\u")) {
        return null
    }
    onPodcastJsonParseForTest?.invoke()
    val obj = runCatching { podcastMetaJson.parseToJsonElement(raw) as? JsonObject }
        .getOrNull()
        ?: return null

    val isPodcastType =
        obj.payloadString("__weiloxMediaType").equals(PODCAST_EPISODE_MEDIA_TYPE, ignoreCase = true) ||
            obj.payloadString("mediaType").equals(PODCAST_EPISODE_MEDIA_TYPE, ignoreCase = true)
    if (!isPodcastType) {
        return null
    }

    val podcastId = obj.payloadString("podcastId")
        ?: albumId?.takeIf { it.isNotBlank() }
        ?: ""
    val podcastTitle = obj.payloadString("podcastTitle")
        ?: obj.payloadString("podcastName")
        ?: albumTitle?.takeIf { it.isNotBlank() }
        ?: ""
    val episodeId = obj.payloadString("episodeId")
        ?: songId.removePrefix(PODCAST_EPISODE_ID_PREFIX).ifBlank { songId }
    val episodeDescription = obj.payloadString("episodeDescription")
        ?: obj.payloadString("description")
        ?: ""
    val publishedAtEpochMs = (obj.payloadLong("publishedAtEpochMs") ?: obj.payloadLong("publishedAt"))
        ?.takeIf { it > 0L }
    val episodeNumber = (obj.payloadInt("episodeNumber") ?: obj.payloadInt("serialNum"))
        ?.takeIf { it in 1 until MAX_VALID_EPISODE_NUMBER }
    val playCount = obj.payloadLong("playCount")?.takeIf { it >= 0L }

    return PodcastEpisodeMeta(
        podcastId = podcastId,
        podcastTitle = podcastTitle,
        episodeId = episodeId,
        episodeDescription = episodeDescription,
        publishedAtEpochMs = publishedAtEpochMs,
        episodeNumber = episodeNumber,
        playCount = playCount,
    )
}

private fun JsonObject.payloadString(key: String): String? {
    val elem = this[key] ?: return null
    if (elem is JsonNull) return null
    val prim = elem as? JsonPrimitive ?: return null
    return prim.contentOrNull
        ?.trim()
        ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) && !it.equals("undefined", ignoreCase = true) }
}

private fun JsonObject.payloadInt(key: String): Int? {
    val prim = this[key] as? JsonPrimitive ?: return null
    return prim.intOrNull ?: prim.doubleOrNull?.toInt()
}

private fun JsonObject.payloadLong(key: String): Long? {
    val prim = this[key] as? JsonPrimitive ?: return null
    return prim.longOrNull ?: prim.doubleOrNull?.toLong()
}
