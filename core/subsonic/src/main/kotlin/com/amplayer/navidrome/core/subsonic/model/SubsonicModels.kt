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

/**
 * Public share link metadata returned by `createShare` and `getShares`.
 * Registered in `compose_stability_config.conf` to keep `:core:subsonic` free of Compose dependencies.
 */
data class SubsonicShare(
    val id: String,
    val url: String,
    val description: String? = null,
    val username: String? = null,
    val created: String? = null,
    val expires: String? = null,
    val lastVisited: String? = null,
    val createdAtEpochMs: Long? = null,
    val expiresAtEpochMs: Long? = null,
    val lastVisitedAtEpochMs: Long? = null,
    val visitCount: Int = 0,
    val entries: ImmutableList<Song> = persistentListOf(),
)

/**
 * Cross-player cloud play queue state returned by `getPlayQueue` / `getPlayQueueByIndex`.
 * Registered in `compose_stability_config.conf` to keep `:core:subsonic` free of Compose dependencies.
 */
data class SubsonicPlayQueue(
    val entries: ImmutableList<Song> = persistentListOf(),
    val currentSongId: String? = null,
    val currentIndex: Int? = null,
    val positionMs: Long = 0L,
    val username: String? = null,
    val changedIso: String? = null,
    val changedEpochMs: Long? = null,
    val changedBy: String? = null,
)
