package com.amplayer.navidrome.core.subsonic.dto

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
internal data class SubsonicEnvelopeDto(
    @SerialName("subsonic-response")
    val response: SubsonicResponseDto,
)

@Serializable
internal data class SubsonicResponseDto(
    val status: String = "",
    val version: String = "",
    val type: String? = null,
    val serverVersion: String? = null,
    val openSubsonic: Boolean = false,
    val error: SubsonicErrorDto? = null,
    val openSubsonicExtensions: List<OpenSubsonicExtensionDto> = emptyList(),
    val albumList2: AlbumList2Dto? = null,
    val album: AlbumId3Dto? = null,
    val artists: ArtistsId3Dto? = null,
    val artist: ArtistId3Dto? = null,
    val playlists: PlaylistsDto? = null,
    val playlist: PlaylistDto? = null,
    val genres: GenresDto? = null,
    val starred2: Starred2Dto? = null,
    val musicFolders: MusicFoldersDto? = null,
    val indexes: IndexesDto? = null,
    val directory: MusicDirectoryDto? = null,
    val searchResult3: SearchResult3Dto? = null,
    val similarSongs2: SongsListDto? = null,
    val randomSongs: SongsListDto? = null,
    val topSongs: SongsListDto? = null,
    val artistInfo2: ArtistInfo2Dto? = null,
    val lyricsList: LyricsListDto? = null,
    val lyrics: LegacyLyricsDto? = null,
    val tokenInfo: TokenInfoDto? = null,
    val shares: SharesDto? = null,
    val playQueue: PlayQueueDto? = null,
    val playQueueByIndex: PlayQueueByIndexDto? = null,
)

@Serializable
internal data class TokenInfoDto(
    val username: JsonPrimitive? = null,
)

@Serializable
internal data class SubsonicErrorDto(
    val code: Int = 0,
    val message: String? = null,
)

@Serializable
internal data class OpenSubsonicExtensionDto(
    val name: String = "",
    val versions: List<Int> = emptyList(),
)

@Serializable
internal data class ArtistRefDto(
    val id: JsonPrimitive? = null,
    val name: String? = null,
)

@Serializable
internal data class ItemGenreDto(
    val name: String? = null,
)

@Serializable
internal data class RecordLabelDto(
    val name: String? = null,
)

@Serializable
internal data class DiscTitleDto(
    val disc: Int? = null,
    val title: String? = null,
)

@Serializable
internal data class ReplayGainDto(
    val trackGain: Double? = null,
    val albumGain: Double? = null,
    val trackPeak: Double? = null,
    val albumPeak: Double? = null,
    val baseGain: Double? = null,
    val fallbackGain: Double? = null,
)

@Serializable
internal data class AlbumList2Dto(
    val album: List<AlbumId3Dto> = emptyList(),
)

@Serializable
internal data class MusicDirectoryDto(
    val id: JsonPrimitive? = null,
    val parent: JsonPrimitive? = null,
    val name: String? = null,
    val child: List<ChildDto> = emptyList(),
)

@Serializable
internal data class ItemDateDto(
    val year: Int? = null,
    val month: Int? = null,
    val day: Int? = null,
)

@Serializable
internal data class AlbumId3Dto(
    val id: JsonPrimitive? = null,
    val name: String? = null,
    val title: String? = null,
    val sortName: String? = null,
    val artist: String? = null,
    val displayArtist: String? = null,
    val artistId: JsonPrimitive? = null,
    val artists: List<ArtistRefDto> = emptyList(),
    val albumArtists: List<ArtistRefDto> = emptyList(),
    val coverArt: JsonPrimitive? = null,
    val songCount: Int? = null,
    val duration: Int? = null,
    val playCount: Long? = null,
    val created: String? = null,
    val starred: String? = null,
    val year: Int? = null,
    val releaseDate: ItemDateDto? = null,
    val originalReleaseDate: ItemDateDto? = null,
    val genre: String? = null,
    val genres: List<ItemGenreDto> = emptyList(),
    val isCompilation: Boolean? = null,
    val discTitles: List<DiscTitleDto> = emptyList(),
    val musicFolderId: JsonPrimitive? = null,
    val copyright: String? = null,
    val recordLabels: List<RecordLabelDto> = emptyList(),
    val releaseTypes: List<String> = emptyList(),
    val song: List<ChildDto> = emptyList(),
)

@Serializable
internal data class ChildDto(
    val id: JsonPrimitive? = null,
    val isDir: Boolean? = null,
    val title: String? = null,
    val album: String? = null,
    val albumId: JsonPrimitive? = null,
    val artist: String? = null,
    val displayArtist: String? = null,
    val artistId: JsonPrimitive? = null,
    val artists: List<ArtistRefDto> = emptyList(),
    val albumArtists: List<ArtistRefDto> = emptyList(),
    val displayAlbumArtist: String? = null,
    val genre: String? = null,
    val genres: List<ItemGenreDto> = emptyList(),
    val coverArt: JsonPrimitive? = null,
    val track: Int? = null,
    val discNumber: Int? = null,
    val year: Int? = null,
    val releaseDate: ItemDateDto? = null,
    val originalReleaseDate: ItemDateDto? = null,
    val duration: Long? = null,
    val size: Long? = null,
    val suffix: String? = null,
    val contentType: String? = null,
    val codec: String? = null,
    val audioCodec: String? = null,
    val bitRate: Int? = null,
    val bitDepth: Int? = null,
    val samplingRate: Int? = null,
    val channelCount: Int? = null,
    val replayGain: ReplayGainDto? = null,
    val playCount: Long? = null,
    val played: String? = null,
    val starred: String? = null,
    val userRating: Int? = null,
    val path: String? = null,
    val musicFolderId: JsonPrimitive? = null,
    val explicitStatus: String? = null,
    val copyright: String? = null,
    val bpm: Int? = null,
    val releaseTypes: List<String> = emptyList(),
)

@Serializable
internal data class ArtistsId3Dto(
    val ignoredArticles: String? = null,
    val index: List<ArtistIndexDto> = emptyList(),
)

@Serializable
internal data class ArtistIndexDto(
    val name: String = "",
    val artist: List<ArtistId3Dto> = emptyList(),
)

@Serializable
internal data class ArtistId3Dto(
    val id: JsonPrimitive? = null,
    val name: String? = null,
    val sortName: String? = null,
    val albumCount: Int? = null,
    val coverArt: JsonPrimitive? = null,
    val artistImageUrl: String? = null,
    val starred: String? = null,
    val roles: List<String> = emptyList(),
    val album: List<AlbumId3Dto> = emptyList(),
)

@Serializable
internal data class PlaylistsDto(
    val playlist: List<PlaylistDto> = emptyList(),
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class PlaylistDto(
    val id: JsonPrimitive? = null,
    val name: String? = null,
    val comment: String? = null,
    val owner: String? = null,
    val public: Boolean? = null,
    @JsonNames("smart", "smartPlaylist") val isSmart: Boolean? = null,
    @SerialName("readonly") @JsonNames("readOnly", "isReadOnly") val isReadOnly: Boolean? = null,
    val songCount: Int? = null,
    val duration: Int? = null,
    val coverArt: JsonPrimitive? = null,
    val created: String? = null,
    val changed: String? = null,
    val entry: List<ChildDto> = emptyList(),
)

@Serializable
internal data class GenresDto(
    val genre: List<GenreDto> = emptyList(),
)

@Serializable
internal data class GenreDto(
    val value: String? = null,
    val name: String? = null,
    val songCount: Int? = null,
    val albumCount: Int? = null,
)

@Serializable
internal data class Starred2Dto(
    val artist: List<ArtistId3Dto> = emptyList(),
    val album: List<AlbumId3Dto> = emptyList(),
    val song: List<ChildDto> = emptyList(),
)

@Serializable
internal data class MusicFoldersDto(
    val musicFolder: List<MusicFolderDto> = emptyList(),
)

@Serializable
internal data class MusicFolderDto(
    val id: JsonPrimitive? = null,
    val name: String? = null,
)

@Serializable
internal data class IndexesDto(
    val lastModified: Long? = null,
    val ignoredArticles: String? = null,
    val shortcut: List<ArtistId3Dto> = emptyList(),
    val index: List<ArtistIndexDto> = emptyList(),
    val child: List<ChildDto> = emptyList(),
)

@Serializable
internal data class SearchResult3Dto(
    val artist: List<ArtistId3Dto> = emptyList(),
    val album: List<AlbumId3Dto> = emptyList(),
    val song: List<ChildDto> = emptyList(),
)

@Serializable
internal data class SongsListDto(
    val song: List<ChildDto> = emptyList(),
)

@Serializable
internal data class ArtistInfo2Dto(
    val biography: String? = null,
    val musicBrainzId: String? = null,
    val lastFmUrl: String? = null,
    val smallImageUrl: String? = null,
    val mediumImageUrl: String? = null,
    val largeImageUrl: String? = null,
    val similarArtist: List<ArtistId3Dto> = emptyList(),
)

@Serializable
internal data class SharesDto(
    val share: List<ShareDto> = emptyList(),
)

@Serializable
internal data class ShareDto(
    val id: JsonPrimitive? = null,
    val url: String? = null,
    val description: String? = null,
    val username: String? = null,
    val created: JsonPrimitive? = null,
    val expires: JsonPrimitive? = null,
    val lastVisited: JsonPrimitive? = null,
    val visitCount: Int? = null,
    val entry: List<ChildDto> = emptyList(),
)

@Serializable
internal data class PlayQueueDto(
    val current: JsonPrimitive? = null,
    val position: Long? = null,
    val username: String? = null,
    val changed: String? = null,
    val changedBy: String? = null,
    val entry: List<ChildDto> = emptyList(),
)

@Serializable
internal data class PlayQueueByIndexDto(
    val currentIndex: Int? = null,
    val position: Long? = null,
    val username: String? = null,
    val changed: String? = null,
    val changedBy: String? = null,
    val entry: List<ChildDto> = emptyList(),
)

internal fun JsonPrimitive?.stringOrNull(): String? =
    this?.contentOrNull?.takeIf { it.isNotBlank() }

internal fun ItemDateDto?.toNormalizedReleaseDate(): com.amplayer.navidrome.core.model.NormalizedReleaseDate? =
    this?.let { com.amplayer.navidrome.core.model.ReleaseDateUtils.fromParts(it.year, it.month, it.day) }

internal fun resolveSubsonicReleaseDate(
    releaseDate: ItemDateDto?,
    originalReleaseDate: ItemDateDto?,
): com.amplayer.navidrome.core.model.NormalizedReleaseDate? {
    val primary = releaseDate.toNormalizedReleaseDate()
    val original = originalReleaseDate.toNormalizedReleaseDate()
    if (primary == null) return original
    if (original != null && original.year == primary.year && original.precision > primary.precision) {
        return original
    }
    return primary
}
