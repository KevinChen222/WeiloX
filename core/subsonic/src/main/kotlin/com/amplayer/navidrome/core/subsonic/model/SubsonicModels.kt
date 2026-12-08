package com.amplayer.navidrome.core.subsonic.model

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * Sorting and filtering types supported by Subsonic `getAlbumList2`.
 */
enum class AlbumListType(val apiValue: String) {
    NEWEST("newest"),
    RECENT("recent"),
    FREQUENT("frequent"),
    ALPHABETICAL_BY_NAME("alphabeticalByName"),
    STARRED("starred"),
    BY_GENRE("byGenre"),
    RANDOM("random"),
}

/**
 * Aggregate result returned by `getAlbum` containing album metadata and ordered tracks.
 */
data class AlbumWithSongs(
    val album: Album,
    val songs: ImmutableList<Song> = persistentListOf(),
)

/**
 * Aggregate result returned by `getArtist` containing artist metadata and discography.
 */
data class ArtistWithAlbums(
    val artist: Artist,
    val albums: ImmutableList<Album> = persistentListOf(),
)

/**
 * Aggregate result returned by `getPlaylist` containing playlist metadata and ordered entries.
 */
data class PlaylistWithSongs(
    val playlist: Playlist,
    val songs: ImmutableList<Song> = persistentListOf(),
)

/**
 * Aggregate result returned by `getStarred2`.
 */
data class StarredItems(
    val artists: ImmutableList<Artist> = persistentListOf(),
    val albums: ImmutableList<Album> = persistentListOf(),
    val songs: ImmutableList<Song> = persistentListOf(),
)

/**
 * Aggregate result returned by `search3`.
 */
data class SearchResults(
    val artists: ImmutableList<Artist> = persistentListOf(),
    val albums: ImmutableList<Album> = persistentListOf(),
    val songs: ImmutableList<Song> = persistentListOf(),
) {
    val isEmpty: Boolean
        get() = artists.isEmpty() && albums.isEmpty() && songs.isEmpty()
}

/**
 * Server metadata returned by `ping`.
 */
data class PingResult(
    val isOpenSubsonic: Boolean = false,
    val type: String? = null,
    val serverVersion: String? = null,
    val apiVersion: String = "1.16.1",
)

/**
 * Alphabetical artist index section returned by `getIndexes`.
 */
data class MusicDirectoryIndex(
    val name: String,
    val artists: ImmutableList<Artist> = persistentListOf(),
)

/**
 * Directory index payload returned by `getIndexes`.
 */
data class IndexesResult(
    val lastModifiedEpochMs: Long? = null,
    val ignoredArticles: String? = null,
    val shortcuts: ImmutableList<Artist> = persistentListOf(),
    val indexes: ImmutableList<MusicDirectoryIndex> = persistentListOf(),
    val children: ImmutableList<Song> = persistentListOf(),
)

/**
 * Artist metadata and similar artists returned by `getArtistInfo2`.
 */
data class SubsonicArtistInfo2(
    val biography: String? = null,
    val musicBrainzId: String? = null,
    val lastFmUrl: String? = null,
    val smallImageUrl: String? = null,
    val mediumImageUrl: String? = null,
    val largeImageUrl: String? = null,
    val similarArtists: ImmutableList<Artist> = persistentListOf(),
)
