package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.AudioTraitSummary
import com.amplayer.navidrome.core.model.PODCAST_EPISODE_ID_PREFIX
import com.amplayer.navidrome.core.model.PODCAST_EPISODE_MEDIA_TYPE
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ReleaseDateUtils
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.http.PluginRequestHeadersMatcher
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Maps raw MusicFree / WeiloX JSON entities into immutable domain models ([Song], [Album],
 * [Artist], [Playlist], [Podcast], and podcast episode [Song]s) while preserving plugin-private
 * properties via [PluginPayloadCodec].
 */
internal class PluginEntityMapper(
    private val payloadCodec: PluginPayloadCodec,
) {
    private val opaqueCoverArtServers = ConcurrentHashMap.newKeySet<ServerId>()

    fun setOpaqueCoverArtEnabled(serverId: ServerId, enabled: Boolean) {
        if (enabled) opaqueCoverArtServers.add(serverId) else opaqueCoverArtServers.remove(serverId)
    }

    fun isOpaqueCoverArtEnabled(serverId: ServerId): Boolean = serverId in opaqueCoverArtServers

    fun resolveCoverArtId(raw: JsonObject, allowOpaqueCoverArtId: Boolean): String? =
        PluginEntityRichMetadataMapper.resolveMediaCoverArtId(raw, allowOpaqueCoverArtId)

    fun mapSong(
        serverId: ServerId,
        raw: JsonObject,
        defaultAlbum: Album? = null,
        defaultTrackNumber: Int? = null,
        allowOpaqueCoverArtId: Boolean = isOpaqueCoverArtEnabled(serverId),
    ): Song? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val title = (raw.str("title") ?: raw.str("name"))?.takeIf { it.isNotBlank() } ?: return null
        val parsedArtists = PluginEntityRichMetadataMapper.parseArtistRefs(raw["artists"] as? JsonArray)
        val parsedAlbumArtists = PluginEntityRichMetadataMapper.parseArtistRefs(raw["albumArtists"] as? JsonArray)
        val artistName = (raw.str("artist") ?: raw.str("singer"))?.takeIf { it.isNotBlank() }
            ?: parsedArtists.takeIf { it.isNotEmpty() }?.joinToString(" / ") { it.name }
            ?: defaultAlbum?.displayArtist
            ?: "Unknown Artist"
        val artistId = raw.str("artistId") ?: parsedArtists.firstOrNull()?.id ?: defaultAlbum?.artistId
        val albumTitle = raw.str("album") ?: defaultAlbum?.title
        val albumId = raw.str("albumId") ?: defaultAlbum?.id
        val artwork = PluginEntityRichMetadataMapper.resolveMediaCoverArtId(raw, allowOpaqueCoverArtId)
            ?: defaultAlbum?.coverArtId
        val durationMs = PluginEntityRichMetadataMapper.parseSongDurationMs(raw)
        val artists = when {
            parsedArtists.isNotEmpty() -> parsedArtists.toImmutableList()
            !artistId.isNullOrBlank() -> persistentListOf(ArtistRef(id = artistId, name = artistName))
            else -> persistentListOf()
        }
        val albumArtists = if (parsedAlbumArtists.isNotEmpty()) {
            parsedAlbumArtists.toImmutableList()
        } else {
            defaultAlbum?.albumArtists ?: persistentListOf()
        }
        val displayAlbumArtist = raw.str("displayAlbumArtist") ?: raw.str("albumArtist")
            ?: parsedAlbumArtists.takeIf { it.isNotEmpty() }?.joinToString(" / ") { it.name }
        val parsedDate = parseRawReleaseDate(raw)
        val year = raw.int("year")?.takeIf { it > 0 } ?: parsedDate?.year ?: defaultAlbum?.year
        val originalReleaseDate = parsedDate?.toIsoString() ?: defaultAlbum?.originalReleaseDate
        val genres = PluginEntityRichMetadataMapper.parseGenres(raw)
            .ifEmpty { defaultAlbum?.genres ?: persistentListOf() }
        val starredAt = PluginEntityRichMetadataMapper.parseTimestampMs(raw, "starredAtEpochMs", "starredAt", "starred")
        val explicitSuffix = raw.str("suffix")?.trim()?.takeIf { it.isNotEmpty() }
        val explicitContentType = (raw.str("contentType") ?: raw.str("mimeType"))?.trim()?.takeIf { it.isNotEmpty() }
        val inferredTraits = AudioTraitSummary.fromJsonObject(raw)
        val effectiveIsHiRes = raw.bool("isHiRes") ?: inferredTraits.hasHiRes
        val effectiveSuffix = explicitSuffix ?: when {
            explicitContentType != null -> null
            effectiveIsHiRes || inferredTraits.hasLossless -> "flac"
            inferredTraits.hasDolbyAtmos -> "eac3joc"
            else -> null
        }

        return Song(
            id = id,
            serverId = serverId,
            title = title,
            albumId = albumId,
            albumTitle = albumTitle,
            displayArtist = artistName,
            artistId = artistId,
            artists = artists,
            albumArtists = albumArtists,
            displayAlbumArtist = displayAlbumArtist,
            genres = genres,
            coverArtId = artwork,
            trackNumber = (raw.int("trackNumber") ?: raw.int("track")) ?: defaultTrackNumber,
            discNumber = (raw.int("discNumber") ?: raw.int("disc") ?: 1).coerceAtLeast(1),
            year = year,
            durationMs = durationMs,
            sizeBytes = (raw.long("sizeBytes") ?: raw.long("size") ?: 0L).coerceAtLeast(0L),
            suffix = effectiveSuffix,
            contentType = explicitContentType,
            bitRateKbps = (raw.int("bitRateKbps") ?: raw.int("bitRate") ?: raw.int("bitrateKbps"))?.takeIf { it > 0 },
            bitDepth = raw.int("bitDepth")?.takeIf { it > 0 },
            samplingRateHz = (raw.int("samplingRateHz") ?: raw.int("samplingRate"))?.takeIf { it > 0 },
            channelCount = (raw.int("channelCount") ?: raw.int("channels"))?.takeIf { it > 0 },
            replayGain = PluginEntityRichMetadataMapper.parseReplayGain(raw["replayGain"]),
            playCount = (raw.long("playCount") ?: 0L).coerceAtLeast(0L),
            isStarred = PluginEntityRichMetadataMapper.parseStarredFlag(raw),
            starredAtEpochMs = starredAt,
            userRating = raw.int("userRating")?.takeIf { it in 1..5 },
            path = raw.str("path")?.takeIf { it.isNotBlank() },
            musicFolderId = raw.str("musicFolderId") ?: defaultAlbum?.musicFolderId,
            isExplicit = PluginAlbumMetadataParser.parseExplicitTriState(raw) ?: false,
            composers = PluginEntityRichMetadataMapper.parseStringList(raw["composers"]),
            createdAtEpochMs = PluginEntityRichMetadataMapper.parseTimestampMs(raw, "createdAtEpochMs", "createdAt", "created"),
            isHiRes = effectiveIsHiRes,
            recordLabel = PluginAlbumMetadataParser.parseRecordLabel(raw) ?: defaultAlbum?.recordLabel,
            catalogNumber = raw.str("catalogNumber") ?: defaultAlbum?.catalogNumber,
            releaseVersion = PluginAlbumMetadataParser.parseReleaseVersion(raw) ?: defaultAlbum?.releaseVersion,
            originalReleaseDate = originalReleaseDate,
            musicBrainzId = raw.str("musicBrainzId"),
            bpm = raw.int("bpm")?.takeIf { it > 0 },
            playedAtEpochMs = PluginEntityRichMetadataMapper.parseTimestampMs(raw, "playedAtEpochMs", "playedAt", "played"),
            expandAlbumOnSinglePlay = raw.bool("expandAlbumOnSinglePlay") ?: false,
            sourcePayloadJson = payloadCodec.encodePayloadSafely(raw),
        )
    }

    fun mapAlbum(
        serverId: ServerId,
        raw: JsonObject,
        fallback: Album? = null,
        allowOpaqueCoverArtId: Boolean = isOpaqueCoverArtEnabled(serverId),
    ): Album? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: fallback?.id ?: return null
        val title = (raw.str("title") ?: raw.str("name"))?.takeIf { it.isNotBlank() } ?: fallback?.title ?: return null
        val parsedArtists = PluginEntityRichMetadataMapper.parseArtistRefs(raw["artists"] as? JsonArray)
        val parsedAlbumArtists = PluginEntityRichMetadataMapper.parseArtistRefs(raw["albumArtists"] as? JsonArray)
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
        val albumArtists = if (parsedAlbumArtists.isNotEmpty()) {
            parsedAlbumArtists.toImmutableList()
        } else {
            fallback?.albumArtists ?: persistentListOf()
        }
        val artwork = PluginEntityRichMetadataMapper.resolveMediaCoverArtId(raw, allowOpaqueCoverArtId)
            ?: fallback?.coverArtId
        val parsedDate = parseRawReleaseDate(raw)
        val year = parsedDate?.year ?: raw.int("year")?.takeIf { it > 0 } ?: fallback?.year
        val originalReleaseDate = parsedDate?.toIsoString() ?: fallback?.originalReleaseDate
        val songCount = (raw.int("worksNum") ?: raw.int("songCount") ?: raw.int("trackCount") ?: fallback?.songCount ?: 0)
            .coerceAtLeast(0)
        val releaseTypes = PluginEntityRichMetadataMapper.parseReleaseTypes(raw["releaseTypes"]).ifEmpty { fallback?.releaseTypes ?: persistentListOf() }
        val genres = PluginEntityRichMetadataMapper.parseGenres(raw).ifEmpty { fallback?.genres ?: persistentListOf() }
        val discTitles = PluginEntityRichMetadataMapper.parseDiscTitles(raw["discTitles"]).ifEmpty { fallback?.discTitles ?: kotlinx.collections.immutable.persistentMapOf() }
        val copyright = PluginAlbumMetadataParser.parseCopyright(raw) ?: fallback?.copyright

        return Album(
            id = id,
            serverId = serverId,
            title = title,
            sortName = raw.str("sortName") ?: fallback?.sortName,
            displayArtist = artist,
            artistId = artistId,
            artists = artists,
            albumArtists = albumArtists,
            coverArtId = artwork,
            year = year,
            genres = genres,
            songCount = songCount,
            durationSec = PluginEntityRichMetadataMapper.parseDurationSec(raw, fallback?.durationSec ?: 0),
            playCount = (raw.long("playCount") ?: fallback?.playCount ?: 0L).coerceAtLeast(0L),
            isStarred = PluginEntityRichMetadataMapper.parseStarredFlag(raw, fallback?.isStarred ?: false),
            starredAtEpochMs = PluginEntityRichMetadataMapper.parseTimestampMs(raw, "starredAtEpochMs", "starredAt", "starred") ?: fallback?.starredAtEpochMs,
            createdAtEpochMs = PluginEntityRichMetadataMapper.parseTimestampMs(raw, "createdAtEpochMs", "createdAt", "created") ?: fallback?.createdAtEpochMs,
            isCompilation = raw.bool("isCompilation") ?: fallback?.isCompilation ?: false,
            discTitles = discTitles,
            musicFolderId = raw.str("musicFolderId") ?: fallback?.musicFolderId,
            copyright = copyright,
            recordLabel = PluginAlbumMetadataParser.parseRecordLabel(raw, copyright) ?: fallback?.recordLabel,
            catalogNumber = raw.str("catalogNumber") ?: fallback?.catalogNumber,
            releaseVersion = PluginAlbumMetadataParser.parseReleaseVersion(raw) ?: fallback?.releaseVersion,
            originalReleaseDate = originalReleaseDate,
            musicBrainzId = raw.str("musicBrainzId") ?: fallback?.musicBrainzId,
            sourcePayloadJson = payloadCodec.mergePayloadJson(raw, fallback?.sourcePayloadJson),
            releaseTypes = releaseTypes,
            description = PluginAlbumMetadataParser.parseDescription(raw) ?: fallback?.description,
            isExplicit = PluginAlbumMetadataParser.parseExplicitTriState(raw) ?: fallback?.isExplicit,
        )
    }

    private fun parseRawReleaseDate(raw: JsonObject) =
        ReleaseDateUtils.parse(raw.str("originalReleaseDate"))
            ?: ReleaseDateUtils.parse(raw.str("releaseDate"))
            ?: ReleaseDateUtils.parse(raw.str("date"))

    fun extractArtistArtwork(raw: JsonObject, allowOpaqueCoverArtId: Boolean = false): String? =
        PluginEntityRichMetadataMapper.resolveArtistCoverArtId(raw, allowOpaqueCoverArtId)

    fun mapArtist(
        serverId: ServerId,
        raw: JsonObject,
        fallback: Artist? = null,
        allowOpaqueCoverArtId: Boolean = isOpaqueCoverArtEnabled(serverId),
    ): Artist? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: fallback?.id ?: return null
        val name = (raw.str("name") ?: raw.str("title"))?.takeIf { it.isNotBlank() } ?: fallback?.name ?: return null
        val artwork = extractArtistArtwork(raw, allowOpaqueCoverArtId)
            ?: fallback?.coverArtId?.takeUnless(String::isBlank)
            ?: fallback?.artistImageUrl?.takeUnless(String::isBlank)
        val imageUrl = PluginPayloadCodec.normalizeHttpUrl(raw.str("artistImageUrl"))
            ?: PluginPayloadCodec.normalizeHttpUrl(artwork)
            ?: fallback?.artistImageUrl
        val parsedAlbumCount = (raw.int("albumNum") ?: raw.int("albumCount") ?: raw.int("worksNum"))?.coerceAtLeast(0)
        val albumCount = when {
            parsedAlbumCount != null && parsedAlbumCount > 0 -> parsedAlbumCount
            fallback != null && fallback.albumCount > 0 -> fallback.albumCount
            else -> parsedAlbumCount ?: 0
        }
        val roles = PluginEntityRichMetadataMapper.parseStringList(raw["roles"])
            .ifEmpty { fallback?.roles ?: persistentListOf() }
        return Artist(
            id = id,
            serverId = serverId,
            name = name,
            sortName = raw.str("sortName") ?: fallback?.sortName,
            albumCount = albumCount,
            coverArtId = artwork,
            artistImageUrl = imageUrl,
            isStarred = PluginEntityRichMetadataMapper.parseStarredFlag(raw, fallback?.isStarred ?: false),
            starredAtEpochMs = PluginEntityRichMetadataMapper.parseTimestampMs(raw, "starredAtEpochMs", "starredAt", "starred")
                ?: fallback?.starredAtEpochMs,
            roles = roles,
            sourcePayloadJson = payloadCodec.mergePayloadJson(raw, fallback?.sourcePayloadJson),
        )
    }

    fun mapPlaylist(
        serverId: ServerId,
        raw: JsonObject,
        isTopList: Boolean = false,
        isReadOnly: Boolean = true,
        fallback: Playlist? = null,
        allowOpaqueCoverArtId: Boolean = isOpaqueCoverArtEnabled(serverId),
    ): Playlist? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: fallback?.id ?: return null
        val name = (raw.str("title") ?: raw.str("name"))?.takeIf { it.isNotBlank() } ?: fallback?.name ?: return null
        val artwork = PluginEntityRichMetadataMapper.resolvePlaylistCoverArtId(raw, allowOpaqueCoverArtId)
            ?: fallback?.coverArtId
        val comment = raw.str("description") ?: raw.str("comment") ?: raw.str("copywriter") ?: fallback?.comment
        val owner = raw.str("owner") ?: raw.str("artist") ?: raw.str("createUserName") ?: fallback?.owner
        val songCount = (raw.int("worksNum") ?: raw.int("songCount") ?: raw.int("trackCount") ?: fallback?.songCount ?: 0)
            .coerceAtLeast(0)
        val isPublic = raw.bool("isPublic")
            ?: raw.bool("public")
            ?: raw.bool("isPrivate")?.let { !it }
            ?: fallback?.isPublic
            ?: true

        return Playlist(
            id = id,
            serverId = serverId,
            name = name,
            comment = comment,
            owner = owner,
            isPublic = isPublic,
            songCount = songCount,
            durationSec = PluginEntityRichMetadataMapper.parseDurationSec(raw, fallback?.durationSec ?: 0),
            coverArtId = artwork,
            createdAtEpochMs = PluginEntityRichMetadataMapper.parseTimestampMs(raw, "createdAtEpochMs", "createdAt", "created")
                ?: fallback?.createdAtEpochMs,
            changedAtEpochMs = PluginEntityRichMetadataMapper.parseTimestampMs(raw, "changedAtEpochMs", "changedAt", "changed", "updatedAt")
                ?: fallback?.changedAtEpochMs,
            isSmart = raw.bool("isSmart") ?: isTopList,
            isReadOnly = raw.bool("isReadOnly") ?: isReadOnly,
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

    private fun normalizeCoverUrl(raw: String?): String? =
        PluginPayloadCodec.normalizeHttpUrl(raw)?.let { PluginRequestHeadersMatcher.substituteArtworkSize(it, null) }

    private companion object {
        const val MAX_PODCAST_DURATION_SECONDS: Double = 86_400.0
        const val MAX_VALID_EPISODE_NUMBER: Int = 1_000_000_000
    }
}
