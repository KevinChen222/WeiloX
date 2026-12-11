package com.amplayer.navidrome.core.model

import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * Sorting and filtering types supported for album shelf and catalog lists.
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
 * Aggregate model containing album metadata and ordered tracks.
 */
data class AlbumWithSongs(
    val album: Album,
    val songs: ImmutableList<Song> = persistentListOf(),
)

/**
 * Aggregate model containing artist metadata and discography.
 */
data class ArtistWithAlbums(
    val artist: Artist,
    val albums: ImmutableList<Album> = persistentListOf(),
)

/**
 * Aggregate model containing playlist metadata and ordered entries.
 */
data class PlaylistWithSongs(
    val playlist: Playlist,
    val songs: ImmutableList<Song> = persistentListOf(),
)

/**
 * Aggregate model grouping starred artists, albums, and songs.
 */
data class StarredItems(
    val artists: ImmutableList<Artist> = persistentListOf(),
    val albums: ImmutableList<Album> = persistentListOf(),
    val songs: ImmutableList<Song> = persistentListOf(),
)

/**
 * Aggregate model grouping search hits across artists, albums, and songs.
 */
data class SearchResults(
    val artists: ImmutableList<Artist> = persistentListOf(),
    val albums: ImmutableList<Album> = persistentListOf(),
    val songs: ImmutableList<Song> = persistentListOf(),
) {
    val isEmpty: Boolean
        get() = artists.isEmpty() && albums.isEmpty() && songs.isEmpty()
}
