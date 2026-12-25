package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Song
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf

/**
 * Ownership classification for playlists returned by a plugin account library.
 */
enum class PluginPlaylistGroup {
    /** Special account "liked songs" playlist, when exposed by the source. */
    LIKED_SONGS,

    /** Playlists created and owned by the signed-in user. */
    CREATED,

    /** Playlists owned by others that the user subscribed to or collected. */
    SUBSCRIBED,
}

/**
 * Paginated account playlist snapshot separating liked, user-created, and subscribed playlists
 * without mutating the Room catalog schema.
 */
data class PluginUserPlaylistsPage(
    val likedPlaylist: Playlist? = null,
    val created: ImmutableList<Playlist> = persistentListOf(),
    val subscribed: ImmutableList<Playlist> = persistentListOf(),
    val page: Int = 1,
    val isEnd: Boolean = true,
) {
    init {
        require(page >= 1) { "PluginUserPlaylistsPage page must be >= 1" }
    }

    val isEmpty: Boolean
        get() = likedPlaylist == null && created.isEmpty() && subscribed.isEmpty()
}

/**
 * Source-provided daily recommended track bundle with optional per-track recommendation reasons.
 */
data class PluginDailyRecommendSongs(
    val songs: ImmutableList<Song> = persistentListOf(),
    val title: String? = null,
    val subtitle: String? = null,
    val dateLabel: String? = null,
    val reasonBySongId: ImmutableMap<String, String> = persistentMapOf(),
) {
    val isEmpty: Boolean
        get() = songs.isEmpty()
}

/**
 * Target collection category for account save / follow / subscribe checks and mutations.
 */
enum class PluginCollectionType(val wireKey: String) {
    PLAYLIST("sheet"),
    ALBUM("album"),
    ARTIST("artist"),
    PODCAST("podcast"),
    ;

    companion object {
        fun fromWireKey(raw: String?): PluginCollectionType? {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "sheet", "playlist" -> PLAYLIST
                "album" -> ALBUM
                "artist", "singer" -> ARTIST
                "podcast", "radio", "djradio", "show" -> PODCAST
                else -> entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }
            }
        }
    }
}

/**
 * Result returned by collection save / subscribe mutations when a source supplies a status message.
 */
data class PluginCollectionSaveResult(
    val saved: Boolean,
    val message: String? = null,
)

/**
 * Parameters for creating a new online playlist in a plugin account.
 */
data class PluginPlaylistCreateRequest(
    val title: String,
    val description: String? = null,
    val isPrivate: Boolean = false,
    val initialSongs: List<Song> = emptyList(),
) {
    init {
        require(title.isNotBlank()) { "PluginPlaylistCreateRequest title must not be blank" }
    }
}
