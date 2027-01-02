package com.amplayer.navidrome.core.pluginruntime.cache

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.serialization.Serializable

@Serializable
internal data class SnapshotEnvelopeDto<T>(
    val schemaVersion: Int = 1,
    val savedAtEpochMs: Long = 0L,
    val payload: T,
)

@Serializable
internal data class SnapshotCatalogPageDto<T>(
    val items: List<T> = emptyList(),
    val isEnd: Boolean = true,
)

@Serializable
internal data class SnapshotArtistRefDto(
    val id: String,
    val name: String,
)

@Serializable
internal data class SnapshotArtistDto(
    val id: String,
    val name: String,
    val albumCount: Int = 0,
    val coverArtId: String? = null,
    val artistImageUrl: String? = null,
    val isStarred: Boolean = false,
    val sourcePayloadJson: String? = null,
) {
    fun toDomain(serverId: ServerId): Artist? {
        if (id.isBlank() || name.isBlank()) return null
        return Artist(
            id = id,
            serverId = serverId,
            name = name,
            albumCount = albumCount.coerceAtLeast(0),
            coverArtId = coverArtId,
            artistImageUrl = artistImageUrl,
            isStarred = isStarred,
            sourcePayloadJson = sourcePayloadJson,
        )
    }
}

@Serializable
internal data class SnapshotAlbumDto(
    val id: String,
    val title: String,
    val displayArtist: String = "",
    val artistId: String? = null,
    val artists: List<SnapshotArtistRefDto> = emptyList(),
    val coverArtId: String? = null,
    val year: Int? = null,
    val originalReleaseDate: String? = null,
    val songCount: Int = 0,
    val isStarred: Boolean = false,
    val sourcePayloadJson: String? = null,
    val releaseTypes: List<String> = emptyList(),
    val description: String? = null,
    val isExplicit: Boolean? = null,
    val genres: List<String> = emptyList(),
    val copyright: String? = null,
    val recordLabel: String? = null,
    val catalogNumber: String? = null,
    val releaseVersion: String? = null,
    val isCompilation: Boolean = false,
    val durationSec: Int = 0,
) {
    fun toDomain(serverId: ServerId): Album? {
        if (id.isBlank() || title.isBlank()) return null
        return Album(
            id = id,
            serverId = serverId,
            title = title,
            displayArtist = displayArtist,
            artistId = artistId,
            artists = artists.mapNotNull { ref ->
                if (ref.id.isBlank() || ref.name.isBlank()) null else ArtistRef(ref.id, ref.name)
            }.toImmutableList(),
            coverArtId = coverArtId,
            year = year,
            genres = genres.toImmutableList(),
            songCount = songCount.coerceAtLeast(0),
            durationSec = durationSec.coerceAtLeast(0),
            isStarred = isStarred,
            isCompilation = isCompilation,
            copyright = copyright,
            recordLabel = recordLabel,
            catalogNumber = catalogNumber,
            releaseVersion = releaseVersion,
            originalReleaseDate = originalReleaseDate,
            sourcePayloadJson = sourcePayloadJson,
            releaseTypes = releaseTypes.toImmutableList(),
            description = description,
            isExplicit = isExplicit,
        )
    }
}

@Serializable
internal data class SnapshotPlaylistDto(
    val id: String,
    val name: String,
    val comment: String? = null,
    val owner: String? = null,
    val isPublic: Boolean = true,
    val songCount: Int = 0,
    val coverArtId: String? = null,
    val isSmart: Boolean = false,
    val isReadOnly: Boolean = true,
    val sourcePayloadJson: String? = null,
) {
    fun toDomain(serverId: ServerId): Playlist? {
        if (id.isBlank() || name.isBlank()) return null
        return Playlist(
            id = id,
            serverId = serverId,
            name = name,
            comment = comment,
            owner = owner,
            isPublic = isPublic,
            songCount = songCount.coerceAtLeast(0),
            coverArtId = coverArtId,
            isSmart = isSmart,
            isReadOnly = isReadOnly,
            sourcePayloadJson = sourcePayloadJson,
        )
    }
}

@Serializable
internal data class SnapshotSongDto(
    val id: String,
    val title: String,
    val albumId: String? = null,
    val albumTitle: String? = null,
    val displayArtist: String = "",
    val artistId: String? = null,
    val artists: List<SnapshotArtistRefDto> = emptyList(),
    val coverArtId: String? = null,
    val trackNumber: Int? = null,
    val discNumber: Int = 1,
    val year: Int? = null,
    val originalReleaseDate: String? = null,
    val durationMs: Long = 0L,
    val isStarred: Boolean = false,
    val isExplicit: Boolean = false,
    val sourcePayloadJson: String? = null,
) {
    fun toDomain(serverId: ServerId): Song? {
        if (id.isBlank() || title.isBlank()) return null
        return Song(
            id = id,
            serverId = serverId,
            title = title,
            albumId = albumId,
            albumTitle = albumTitle,
            displayArtist = displayArtist,
            artistId = artistId,
            artists = artists.mapNotNull { ref ->
                if (ref.id.isBlank() || ref.name.isBlank()) null else ArtistRef(ref.id, ref.name)
            }.toImmutableList(),
            coverArtId = coverArtId,
            trackNumber = trackNumber,
            discNumber = discNumber.coerceAtLeast(1),
            year = year,
            originalReleaseDate = originalReleaseDate,
            durationMs = durationMs.coerceAtLeast(0L),
            isStarred = isStarred,
            isExplicit = isExplicit,
            sourcePayloadJson = sourcePayloadJson,
        )
    }
}

@Serializable
internal data class SnapshotPodcastDto(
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
) {
    fun toDomain(serverId: ServerId): Podcast? {
        if (id.isBlank() || title.isBlank()) return null
        return Podcast(
            id = id,
            title = title,
            host = host,
            hostId = hostId,
            description = description,
            category = category,
            coverArt = coverArt,
            episodeCount = episodeCount.coerceAtLeast(0),
            subscriberCount = subscriberCount.coerceAtLeast(0L),
            playCount = playCount.coerceAtLeast(0L),
            latestEpisodeTimeMs = latestEpisodeTimeMs?.takeIf { it > 0L },
            subscribed = subscribed,
            sourcePayloadJson = sourcePayloadJson,
            serverId = serverId,
        )
    }
}

@Serializable
internal data class SnapshotEpisodeResumeDto(
    val episodeId: String,
    val podcastId: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val completed: Boolean = false,
) {
    fun toDomain(): EpisodeResumeProgress? {
        if (episodeId.isBlank()) return null
        return EpisodeResumeProgress(
            episodeId = episodeId,
            podcastId = podcastId,
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            updatedAtMs = updatedAtMs.coerceAtLeast(0L),
            completed = completed,
        )
    }
}

@Serializable
internal data class SnapshotShelfItemDto(
    val kind: String,
    val eyebrow: String? = null,
    val subtitleOverride: String? = null,
    val isExplicit: Boolean = false,
    val album: SnapshotAlbumDto? = null,
    val playlist: SnapshotPlaylistDto? = null,
    val podcast: SnapshotPodcastDto? = null,
    val song: SnapshotSongDto? = null,
    val artist: SnapshotArtistDto? = null,
) {
    fun toDomain(serverId: ServerId): PluginShelfItem? = when (kind) {
        KIND_ALBUM -> album?.toDomain(serverId)?.let {
            PluginShelfItem.AlbumItem(album = it, eyebrow = eyebrow, isExplicit = isExplicit || it.isExplicit == true)
        }
        KIND_PLAYLIST -> playlist?.toDomain(serverId)?.let {
            PluginShelfItem.PlaylistItem(playlist = it, eyebrow = eyebrow, subtitleOverride = subtitleOverride, isExplicit = isExplicit)
        }
        KIND_PODCAST -> podcast?.toDomain(serverId)?.let {
            PluginShelfItem.PodcastItem(podcast = it, eyebrow = eyebrow, subtitleOverride = subtitleOverride, isExplicit = isExplicit)
        }
        KIND_SONG -> song?.toDomain(serverId)?.let {
            PluginShelfItem.SongItem(song = it, eyebrow = eyebrow, subtitleOverride = subtitleOverride, isExplicit = isExplicit || it.isExplicit)
        }
        KIND_ARTIST -> artist?.toDomain(serverId)?.let {
            PluginShelfItem.ArtistItem(artist = it, eyebrow = eyebrow, subtitleOverride = subtitleOverride, isExplicit = isExplicit)
        }
        else -> null
    }

    companion object {
        const val KIND_ALBUM = "album"
        const val KIND_PLAYLIST = "playlist"
        const val KIND_PODCAST = "podcast"
        const val KIND_SONG = "song"
        const val KIND_ARTIST = "artist"
    }
}

@Serializable
internal data class SnapshotHomeSectionDto(
    val id: String,
    val title: String,
    val items: List<SnapshotShelfItemDto> = emptyList(),
    val subtitle: String? = null,
    val displayStyle: String? = null,
    val attribution: SnapshotSectionAttributionDto? = null,
    val hasMore: Boolean = false,
    val seeAllTargetId: String? = null,
)

@Serializable
internal data class SnapshotHomeFeedDto(
    val heroItems: List<SnapshotShelfItemDto> = emptyList(),
    val sections: List<SnapshotHomeSectionDto> = emptyList(),
    val dailyRecommendPlaylists: List<SnapshotPlaylistDto> = emptyList(),
) {
    fun toDomain(serverId: ServerId): PluginHomeShelfFeed = PluginHomeShelfFeed(
        heroItems = heroItems.mapNotNull { it.toDomain(serverId) }.toImmutableList(),
        sections = sections.mapNotNull { sec ->
            if (sec.id.isBlank() || sec.title.isBlank()) return@mapNotNull null
            PluginHomeShelfSection(
                id = sec.id,
                title = sec.title,
                items = sec.items.mapNotNull { it.toDomain(serverId) }.toImmutableList(),
                subtitle = sec.subtitle,
                displayStyle = parseSnapshotDisplayStyle(sec.displayStyle),
                attribution = sec.attribution?.toDomain(),
                hasMore = sec.hasMore,
                seeAllTargetId = sec.seeAllTargetId?.trim()?.takeIf { it.isNotEmpty() },
            )
        }.toImmutableList(),
        dailyRecommendPlaylists = dailyRecommendPlaylists.mapNotNull { it.toDomain(serverId) }.toImmutableList(),
    )
}

@Serializable
internal data class SnapshotDailyRecommendSongsDto(
    val songs: List<SnapshotSongDto> = emptyList(),
    val title: String? = null,
    val subtitle: String? = null,
    val dateLabel: String? = null,
    val reasonBySongId: Map<String, String> = emptyMap(),
) {
    fun toDomain(serverId: ServerId): PluginDailyRecommendSongs = PluginDailyRecommendSongs(
        songs = songs.mapNotNull { it.toDomain(serverId) }.toImmutableList(),
        title = title,
        subtitle = subtitle,
        dateLabel = dateLabel,
        reasonBySongId = reasonBySongId.toImmutableMap(),
    )
}

@Serializable
internal data class SnapshotUserPlaylistsDto(
    val likedPlaylist: SnapshotPlaylistDto? = null,
    val created: List<SnapshotPlaylistDto> = emptyList(),
    val subscribed: List<SnapshotPlaylistDto> = emptyList(),
    val isEnd: Boolean = true,
) {
    fun toDomain(serverId: ServerId): PluginUserPlaylistsPage = PluginUserPlaylistsPage(
        likedPlaylist = likedPlaylist?.toDomain(serverId),
        created = created.mapNotNull { it.toDomain(serverId) }.toImmutableList(),
        subscribed = subscribed.mapNotNull { it.toDomain(serverId) }.toImmutableList(),
        page = 1,
        isEnd = isEnd,
    )
}

internal fun Artist.toDto(sanitize: (String?) -> String?): SnapshotArtistDto = SnapshotArtistDto(
    id = id,
    name = name,
    albumCount = albumCount,
    coverArtId = coverArtId,
    artistImageUrl = artistImageUrl,
    isStarred = isStarred,
    sourcePayloadJson = sanitize(sourcePayloadJson),
)

internal fun Album.toDto(sanitize: (String?) -> String?): SnapshotAlbumDto = SnapshotAlbumDto(
    id = id,
    title = title,
    displayArtist = displayArtist,
    artistId = artistId,
    artists = artists.map { SnapshotArtistRefDto(it.id, it.name) },
    coverArtId = coverArtId,
    year = year,
    originalReleaseDate = originalReleaseDate,
    songCount = songCount,
    isStarred = isStarred,
    sourcePayloadJson = sanitize(sourcePayloadJson),
    releaseTypes = releaseTypes.toList(),
    description = description,
    isExplicit = isExplicit,
    genres = genres.toList(),
    copyright = copyright,
    recordLabel = recordLabel,
    catalogNumber = catalogNumber,
    releaseVersion = releaseVersion,
    isCompilation = isCompilation,
    durationSec = durationSec,
)

internal fun Playlist.toDto(sanitize: (String?) -> String?): SnapshotPlaylistDto = SnapshotPlaylistDto(
    id = id,
    name = name,
    comment = comment,
    owner = owner,
    isPublic = isPublic,
    songCount = songCount,
    coverArtId = coverArtId,
    isSmart = isSmart,
    isReadOnly = isReadOnly,
    sourcePayloadJson = sanitize(sourcePayloadJson),
)

internal fun Song.toDto(sanitize: (String?) -> String?): SnapshotSongDto = SnapshotSongDto(
    id = id,
    title = title,
    albumId = albumId,
    albumTitle = albumTitle,
    displayArtist = displayArtist,
    artistId = artistId,
    artists = artists.map { SnapshotArtistRefDto(it.id, it.name) },
    coverArtId = coverArtId,
    trackNumber = trackNumber,
    discNumber = discNumber,
    year = year,
    originalReleaseDate = originalReleaseDate,
    durationMs = durationMs,
    isStarred = isStarred,
    isExplicit = isExplicit,
    sourcePayloadJson = sanitize(sourcePayloadJson),
)

internal fun Podcast.toDto(sanitize: (String?) -> String?): SnapshotPodcastDto = SnapshotPodcastDto(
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
    sourcePayloadJson = sanitize(sourcePayloadJson),
)

internal fun EpisodeResumeProgress.toDto(): SnapshotEpisodeResumeDto = SnapshotEpisodeResumeDto(
    episodeId = episodeId,
    podcastId = podcastId,
    positionMs = positionMs,
    durationMs = durationMs,
    updatedAtMs = updatedAtMs,
    completed = completed,
)

internal fun PluginShelfItem.toDto(sanitize: (String?) -> String?): SnapshotShelfItemDto = when (this) {
    is PluginShelfItem.AlbumItem -> SnapshotShelfItemDto(kind = SnapshotShelfItemDto.KIND_ALBUM, eyebrow = eyebrow, isExplicit = isExplicit, album = album.toDto(sanitize))
    is PluginShelfItem.PlaylistItem -> SnapshotShelfItemDto(kind = SnapshotShelfItemDto.KIND_PLAYLIST, eyebrow = eyebrow, subtitleOverride = subtitleOverride, isExplicit = isExplicit, playlist = playlist.toDto(sanitize))
    is PluginShelfItem.PodcastItem -> SnapshotShelfItemDto(kind = SnapshotShelfItemDto.KIND_PODCAST, eyebrow = eyebrow, subtitleOverride = subtitleOverride, isExplicit = isExplicit, podcast = podcast.toDto(sanitize))
    is PluginShelfItem.SongItem -> SnapshotShelfItemDto(kind = SnapshotShelfItemDto.KIND_SONG, eyebrow = eyebrow, subtitleOverride = subtitleOverride, isExplicit = isExplicit, song = song.toDto(sanitize))
    is PluginShelfItem.ArtistItem -> SnapshotShelfItemDto(kind = SnapshotShelfItemDto.KIND_ARTIST, eyebrow = eyebrow, subtitleOverride = subtitleOverride, isExplicit = isExplicit, artist = artist.toDto(sanitize))
}

internal fun PluginHomeShelfFeed.toDto(sanitize: (String?) -> String?): SnapshotHomeFeedDto = SnapshotHomeFeedDto(
    heroItems = heroItems.map { it.toDto(sanitize) },
    sections = sections.map { sec ->
        SnapshotHomeSectionDto(
            id = sec.id,
            title = sec.title,
            items = sec.items.map { it.toDto(sanitize) },
            subtitle = sec.subtitle,
            displayStyle = sec.displayStyle.wireValue,
            attribution = sec.attribution?.toDto(),
            hasMore = sec.hasMore,
            seeAllTargetId = sec.seeAllTargetId,
        )
    },
    dailyRecommendPlaylists = dailyRecommendPlaylists.map { it.toDto(sanitize) },
)

internal fun PluginDailyRecommendSongs.toDto(sanitize: (String?) -> String?): SnapshotDailyRecommendSongsDto =
    SnapshotDailyRecommendSongsDto(
        songs = songs.map { it.toDto(sanitize) },
        title = title,
        subtitle = subtitle,
        dateLabel = dateLabel,
        reasonBySongId = reasonBySongId,
    )

internal fun PluginUserPlaylistsPage.toDto(sanitize: (String?) -> String?): SnapshotUserPlaylistsDto =
    SnapshotUserPlaylistsDto(
        likedPlaylist = likedPlaylist?.toDto(sanitize),
        created = created.map { it.toDto(sanitize) },
        subscribed = subscribed.map { it.toDto(sanitize) },
        isEnd = isEnd,
    )
