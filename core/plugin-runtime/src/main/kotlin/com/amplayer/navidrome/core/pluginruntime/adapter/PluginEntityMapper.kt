package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.PODCAST_EPISODE_ID_PREFIX
import com.amplayer.navidrome.core.model.PODCAST_EPISODE_MEDIA_TYPE
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ReleaseDateUtils
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.http.PluginRequestHeadersMatcher
import java.util.Locale
import kotlin.math.roundToLong
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Maps raw MusicFree / WeiloX JSON entities into immutable domain models ([Song], [Album],
 * [Artist], [Playlist], [Podcast], and podcast episode [Song]s) while preserving plugin-private
 * properties via [PluginPayloadCodec].
 */
internal class PluginEntityMapper(
    private val payloadCodec: PluginPayloadCodec,
) {
    fun mapSong(
        serverId: ServerId,
        raw: JsonObject,
        defaultAlbum: Album? = null,
        defaultTrackNumber: Int? = null,
    ): Song? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val title = (raw.str("title") ?: raw.str("name"))?.takeIf { it.isNotBlank() } ?: return null
        val parsedArtists = parseArtistRefs(raw["artists"] as? JsonArray)
        val artistName = (raw.str("artist") ?: raw.str("singer"))?.takeIf { it.isNotBlank() }
            ?: parsedArtists.takeIf { it.isNotEmpty() }?.joinToString(" / ") { it.name }
            ?: defaultAlbum?.displayArtist
            ?: "Unknown Artist"
        val artistId = raw.str("artistId") ?: parsedArtists.firstOrNull()?.id ?: defaultAlbum?.artistId
        val albumTitle = raw.str("album") ?: defaultAlbum?.title
        val albumId = raw.str("albumId") ?: defaultAlbum?.id
        val artwork = PluginPayloadCodec.normalizeHttpUrl(raw.str("artwork") ?: raw.str("coverImg") ?: raw.str("picUrl"))
            ?: defaultAlbum?.coverArtId
        val rawDuration = raw.double("duration")
        val durationMs = when {
            rawDuration == null || rawDuration <= 0.0 -> 0L
            rawDuration > 36_000.0 -> rawDuration.roundToLong()
            else -> (rawDuration * 1_000.0).roundToLong()
        }
        val artists = when {
            parsedArtists.isNotEmpty() -> parsedArtists.toImmutableList()
            !artistId.isNullOrBlank() -> persistentListOf(ArtistRef(id = artistId, name = artistName))
            else -> persistentListOf()
        }
        val parsedDate = parseRawReleaseDate(raw)
        val year = raw.int("year")?.takeIf { it > 0 } ?: parsedDate?.year ?: defaultAlbum?.year
        val originalReleaseDate = parsedDate?.toIsoString() ?: defaultAlbum?.originalReleaseDate

        return Song(
            id = id,
            serverId = serverId,
            title = title,
            albumId = albumId,
            albumTitle = albumTitle,
            displayArtist = artistName,
            artistId = artistId,
            artists = artists,
            coverArtId = artwork,
            trackNumber = raw.int("trackNumber") ?: defaultTrackNumber,
            durationMs = durationMs.coerceAtLeast(0L),
            year = year,
            userRating = raw.int("userRating")?.takeIf { it in 1..5 },
            originalReleaseDate = originalReleaseDate,
            sourcePayloadJson = payloadCodec.encodePayloadSafely(raw),
        )
    }

    fun mapAlbum(
        serverId: ServerId,
        raw: JsonObject,
        fallback: Album? = null,
    ): Album? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: fallback?.id ?: return null
        val title = (raw.str("title") ?: raw.str("name"))?.takeIf { it.isNotBlank() } ?: fallback?.title ?: return null
        val parsedArtists = parseArtistRefs(raw["artists"] as? JsonArray)
        val artist = (raw.str("artist") ?: raw.str("singer"))?.takeIf { it.isNotBlank() }
            ?: parsedArtists.takeIf { it.isNotEmpty() }?.joinToString(" / ") { it.name }
            ?: fallback?.displayArtist
            ?: ""
        val artistId = raw.str("artistId") ?: parsedArtists.firstOrNull()?.id ?: fallback?.artistId
        val artists = when {
            parsedArtists.isNotEmpty() -> parsedArtists.toImmutableList()
            fallback != null && fallback.artists.isNotEmpty() -> fallback.artists
            !artistId.isNullOrBlank() && artist.isNotBlank() ->
                persistentListOf(ArtistRef(id = artistId, name = artist))
            else -> persistentListOf()
        }
        val artwork = PluginPayloadCodec.normalizeHttpUrl(raw.str("artwork") ?: raw.str("coverImg") ?: raw.str("picUrl"))
            ?: fallback?.coverArtId
        val parsedDate = parseRawReleaseDate(raw)
        val year = parsedDate?.year ?: raw.int("year")?.takeIf { it > 0 } ?: fallback?.year
        val originalReleaseDate = parsedDate?.toIsoString() ?: fallback?.originalReleaseDate
        val songCount = (raw.int("worksNum") ?: raw.int("songCount") ?: raw.int("trackCount") ?: fallback?.songCount ?: 0)
            .coerceAtLeast(0)
        val parsedReleaseTypes = parseReleaseTypes(raw["releaseTypes"])
        val releaseTypes = parsedReleaseTypes.ifEmpty { fallback?.releaseTypes ?: persistentListOf() }

        return Album(
            id = id,
            serverId = serverId,
            title = title,
            displayArtist = artist,
            artistId = artistId,
            artists = artists,
            coverArtId = artwork,
            year = year,
            songCount = songCount,
            originalReleaseDate = originalReleaseDate,
            sourcePayloadJson = payloadCodec.mergePayloadJson(raw, fallback?.sourcePayloadJson),
            releaseTypes = releaseTypes,
        )
    }

    private fun parseRawReleaseDate(raw: JsonObject) =
        ReleaseDateUtils.parse(raw.str("originalReleaseDate"))
            ?: ReleaseDateUtils.parse(raw.str("releaseDate"))
            ?: ReleaseDateUtils.parse(raw.str("date"))

    fun extractArtistArtwork(raw: JsonObject): String? =
        PluginPayloadCodec.normalizeHttpUrl(raw.str("avatar"))
            ?: PluginPayloadCodec.normalizeHttpUrl(raw.str("artwork"))
            ?: PluginPayloadCodec.normalizeHttpUrl(raw.str("picUrl"))

    fun mapArtist(
        serverId: ServerId,
        raw: JsonObject,
        fallback: Artist? = null,
    ): Artist? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: fallback?.id ?: return null
        val name = (raw.str("name") ?: raw.str("title"))?.takeIf { it.isNotBlank() } ?: fallback?.name ?: return null
        val artwork = extractArtistArtwork(raw)
            ?: fallback?.coverArtId?.takeUnless(String::isBlank)
            ?: fallback?.artistImageUrl?.takeUnless(String::isBlank)
        val parsedAlbumCount = (raw.int("albumNum") ?: raw.int("albumCount") ?: raw.int("worksNum"))?.coerceAtLeast(0)
        val albumCount = when {
            parsedAlbumCount != null && parsedAlbumCount > 0 -> parsedAlbumCount
            fallback != null && fallback.albumCount > 0 -> fallback.albumCount
            else -> parsedAlbumCount ?: 0
        }
        return Artist(
            id = id,
            serverId = serverId,
            name = name,
            sortName = fallback?.sortName,
            albumCount = albumCount,
            coverArtId = artwork,
            artistImageUrl = artwork,
            isStarred = fallback?.isStarred ?: false,
            starredAtEpochMs = fallback?.starredAtEpochMs,
            roles = fallback?.roles ?: persistentListOf(),
            sourcePayloadJson = payloadCodec.mergePayloadJson(raw, fallback?.sourcePayloadJson),
        )
    }

    fun mapPlaylist(
        serverId: ServerId,
        raw: JsonObject,
        isTopList: Boolean = false,
        isReadOnly: Boolean = true,
        fallback: Playlist? = null,
    ): Playlist? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: fallback?.id ?: return null
        val name = (raw.str("title") ?: raw.str("name"))?.takeIf { it.isNotBlank() } ?: fallback?.name ?: return null
        val artwork = PluginPayloadCodec.normalizeHttpUrl(raw.str("coverImg") ?: raw.str("artwork") ?: raw.str("picUrl"))
            ?: fallback?.coverArtId
        val comment = raw.str("description") ?: raw.str("copywriter") ?: fallback?.comment
        val owner = raw.str("artist") ?: raw.str("createUserName") ?: fallback?.owner
        val songCount = (raw.int("worksNum") ?: raw.int("songCount") ?: raw.int("trackCount") ?: fallback?.songCount ?: 0)
            .coerceAtLeast(0)

        return Playlist(
            id = id,
            serverId = serverId,
            name = name,
            comment = comment,
            owner = owner,
            isPublic = raw.bool("isPrivate")?.let { !it } ?: fallback?.isPublic ?: true,
            songCount = songCount,
            coverArtId = artwork,
            isSmart = isTopList,
            isReadOnly = isReadOnly,
            sourcePayloadJson = payloadCodec.mergePayloadJson(raw, fallback?.sourcePayloadJson),
        )
    }

    fun mapPodcast(
        serverId: ServerId,
        raw: JsonObject,
        fallback: Podcast? = null,
    ): Podcast? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: fallback?.id ?: return null
        val title = (raw.str("title") ?: raw.str("name"))?.takeIf { it.isNotBlank() }
            ?: fallback?.title
            ?: return null
        val djObj = raw["dj"] as? JsonObject
        val host = (
            raw.str("host")
                ?: raw.str("author")
                ?: raw.str("artist")
                ?: djObj?.let { it.str("nickname") ?: it.str("name") }
                ?: raw.str("dj")
            )?.takeIf { it.isNotBlank() }
            ?: fallback?.host
            ?: ""
        val hostId = raw.str("hostId")
            ?: djObj?.let { it.str("userId") ?: it.str("id") }
            ?: fallback?.hostId
        val description = (
            raw.str("description")
                ?: raw.str("desc")
                ?: raw.str("summary")
            ) ?: fallback?.description ?: ""
        val category = raw.str("category") ?: fallback?.category ?: ""
        val coverArt = normalizeCoverUrl(
            raw.str("artwork")
                ?: raw.str("coverImg")
                ?: raw.str("picUrl")
                ?: raw.str("coverUrl"),
        ) ?: fallback?.coverArt
        val episodeCount = (
            raw.int("episodeCount")
                ?: raw.int("programCount")
                ?: raw.int("worksNum")
                ?: fallback?.episodeCount
                ?: 0
            ).coerceAtLeast(0)
        val subscriberCount = (
            raw.long("subscriberCount")
                ?: raw.long("subCount")
                ?: fallback?.subscriberCount
                ?: 0L
            ).coerceAtLeast(0L)
        val playCount = (raw.long("playCount") ?: fallback?.playCount ?: 0L).coerceAtLeast(0L)
        val latestEpisodeTimeMs = (
            raw.long("latestEpisodeTimeMs")
                ?: raw.long("lastUpdateTime")
                ?: raw.long("lastProgramCreateTime")
            )?.takeIf { it > 0L } ?: fallback?.latestEpisodeTimeMs
        val subscribed = raw.bool("subscribed") ?: raw.bool("subed") ?: fallback?.subscribed ?: false

        return Podcast(
            id = id,
            title = title,
            host = host,
            hostId = hostId,
            description = description,
            category = category,
            coverArt = coverArt,
            episodeCount = episodeCount,
            subscriberCount = subscriberCount,
            playCount = playCount,
            latestEpisodeTimeMs = latestEpisodeTimeMs,
            subscribed = subscribed,
            sourcePayloadJson = payloadCodec.mergePayloadJson(raw, fallback?.sourcePayloadJson),
            serverId = serverId,
        )
    }

    fun mapPodcastEpisode(
        serverId: ServerId,
        raw: JsonObject,
        defaultPodcast: Podcast? = null,
        defaultTrackNumber: Int? = null,
    ): Song? {
        val rawIdField = raw.str("id")?.trim()?.takeIf { it.isNotEmpty() }
        val explicitEpisodeId = raw.str("episodeId")?.trim()?.takeIf { it.isNotEmpty() }
        val canonicalEpisodeId = explicitEpisodeId
            ?: rawIdField?.removePrefix(PODCAST_EPISODE_ID_PREFIX)?.takeIf { it.isNotEmpty() }
            ?: return null
        val songId = when {
            rawIdField != null && rawIdField.startsWith(PODCAST_EPISODE_ID_PREFIX) -> rawIdField
            rawIdField != null -> "$PODCAST_EPISODE_ID_PREFIX$rawIdField"
            canonicalEpisodeId.startsWith(PODCAST_EPISODE_ID_PREFIX) -> canonicalEpisodeId
            else -> "$PODCAST_EPISODE_ID_PREFIX$canonicalEpisodeId"
        }
        val title = (raw.str("title") ?: raw.str("name"))?.takeIf { it.isNotBlank() } ?: return null
        val djObj = raw["dj"] as? JsonObject
        val host = (
            raw.str("artist")
                ?: raw.str("host")
                ?: raw.str("author")
                ?: djObj?.let { it.str("nickname") ?: it.str("name") }
                ?: raw.str("dj")
            )?.takeIf { it.isNotBlank() }
            ?: defaultPodcast?.host?.takeIf { it.isNotBlank() }
            ?: ""
        val hostId = raw.str("hostId")
            ?: raw.str("artistId")
            ?: djObj?.let { it.str("userId") ?: it.str("id") }
            ?: defaultPodcast?.hostId
        val podcastId = (
            raw.str("podcastId")
                ?: raw.str("radioId")
                ?: raw.str("albumId")
            )?.takeIf { it.isNotBlank() }
            ?: defaultPodcast?.id
        val podcastTitle = (
            raw.str("podcastTitle")
                ?: raw.str("podcastName")
                ?: raw.str("album")
            )?.takeIf { it.isNotBlank() }
            ?: defaultPodcast?.title
        val artwork = normalizeCoverUrl(
            raw.str("artwork")
                ?: raw.str("coverUrl")
                ?: raw.str("coverImg")
                ?: raw.str("picUrl"),
        ) ?: defaultPodcast?.coverArt

        val explicitDurationMs = raw.long("durationMs")?.takeIf { it > 0L }
        val rawDuration = raw.double("duration")
        val durationMs = when {
            explicitDurationMs != null -> explicitDurationMs
            rawDuration == null || rawDuration <= 0.0 -> 0L
            rawDuration > MAX_PODCAST_DURATION_SECONDS -> rawDuration.roundToLong()
            else -> (rawDuration * 1_000.0).roundToLong()
        }.coerceAtLeast(0L)

        val episodeDescription = (
            raw.str("episodeDescription")
                ?: raw.str("description")
                ?: raw.str("desc")
            )?.trim().orEmpty()
        val publishedAtEpochMs = (
            raw.long("publishedAtEpochMs")
                ?: raw.long("publishedAt")
                ?: raw.long("scheduledPublishTime")
                ?: raw.long("createTime")
            )?.takeIf { it > 0L }
        val episodeNumber = (raw.int("episodeNumber") ?: raw.int("serialNum"))
            ?.takeIf { it in 1 until MAX_VALID_EPISODE_NUMBER }
        val playCount = (raw.long("playCount") ?: raw.long("listenerCount"))?.takeIf { it >= 0L }

        val mergedPayload = LinkedHashMap<String, JsonElement>(raw.size + 10)
        mergedPayload.putAll(raw)
        mergedPayload["__weiloxMediaType"] = JsonPrimitive(PODCAST_EPISODE_MEDIA_TYPE)
        mergedPayload["mediaType"] = JsonPrimitive(PODCAST_EPISODE_MEDIA_TYPE)
        mergedPayload["id"] = JsonPrimitive(songId)
        mergedPayload["episodeId"] = JsonPrimitive(canonicalEpisodeId)
        podcastId?.let { mergedPayload["podcastId"] = JsonPrimitive(it) }
        podcastTitle?.let { mergedPayload["podcastTitle"] = JsonPrimitive(it) }
        if (episodeDescription.isNotEmpty()) {
            mergedPayload["episodeDescription"] = JsonPrimitive(episodeDescription)
        }
        publishedAtEpochMs?.let { mergedPayload["publishedAtEpochMs"] = JsonPrimitive(it) }
        episodeNumber?.let { mergedPayload["episodeNumber"] = JsonPrimitive(it) }
        playCount?.let { mergedPayload["playCount"] = JsonPrimitive(it) }

        val artists = if (!hostId.isNullOrBlank() && host.isNotBlank()) {
            persistentListOf(ArtistRef(id = hostId, name = host))
        } else {
            persistentListOf()
        }

        return Song(
            id = songId,
            serverId = serverId,
            title = title,
            albumId = podcastId,
            albumTitle = podcastTitle,
            displayArtist = host,
            artistId = hostId,
            artists = artists,
            coverArtId = artwork,
            trackNumber = episodeNumber ?: raw.int("trackNumber") ?: defaultTrackNumber,
            durationMs = durationMs,
            playCount = playCount ?: 0L,
            userRating = raw.int("userRating")?.takeIf { it in 1..5 },
            createdAtEpochMs = publishedAtEpochMs,
            sourcePayloadJson = payloadCodec.encodePayloadSafely(JsonObject(mergedPayload)),
        )
    }

    private fun parseReleaseTypes(element: JsonElement?): ImmutableList<String> {
        val rawValues = when (element) {
            is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull }
            is JsonPrimitive -> if (element.isString) listOfNotNull(element.contentOrNull) else emptyList()
            else -> emptyList()
        }
        if (rawValues.isEmpty()) return persistentListOf()
        val seen = LinkedHashSet<String>(rawValues.size)
        for (raw in rawValues) {
            val normalized = raw.trim().lowercase(Locale.ROOT)
            if (normalized.isNotEmpty()) {
                seen.add(normalized)
            }
        }
        return seen.toImmutableList()
    }

    private fun parseArtistRefs(array: JsonArray?): List<ArtistRef> {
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

    private fun normalizeCoverUrl(raw: String?): String? =
        PluginPayloadCodec.normalizeHttpUrl(raw)?.let { PluginRequestHeadersMatcher.substituteArtworkSize(it, null) }

    private companion object {
        const val MAX_PODCAST_DURATION_SECONDS: Double = 86_400.0
        const val MAX_VALID_EPISODE_NUMBER: Int = 1_000_000_000
    }
}
