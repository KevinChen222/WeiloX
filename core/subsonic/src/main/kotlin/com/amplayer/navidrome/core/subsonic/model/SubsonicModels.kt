package com.amplayer.navidrome.core.subsonic.model

import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

typealias AlbumListType = com.amplayer.navidrome.core.model.AlbumListType
typealias AlbumWithSongs = com.amplayer.navidrome.core.model.AlbumWithSongs
typealias ArtistWithAlbums = com.amplayer.navidrome.core.model.ArtistWithAlbums
typealias PlaylistWithSongs = com.amplayer.navidrome.core.model.PlaylistWithSongs
typealias StarredItems = com.amplayer.navidrome.core.model.StarredItems
typealias SearchResults = com.amplayer.navidrome.core.model.SearchResults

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
