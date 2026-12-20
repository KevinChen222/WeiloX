package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Artist
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * Optional artist biography, similar artists, photo, and external metadata returned by a plugin
 * `getArtistInfo(artist)` hook.
 */
data class PluginArtistInfo(
    val biography: String? = null,
    val similarArtists: ImmutableList<Artist> = persistentListOf(),
    val musicBrainzId: String? = null,
    val externalUrl: String? = null,
    val avatarUrl: String? = null,
) {
    val isEmpty: Boolean
        get() = biography.isNullOrBlank() &&
            similarArtists.isEmpty() &&
            musicBrainzId.isNullOrBlank() &&
            externalUrl.isNullOrBlank() &&
            avatarUrl.isNullOrBlank()
}
