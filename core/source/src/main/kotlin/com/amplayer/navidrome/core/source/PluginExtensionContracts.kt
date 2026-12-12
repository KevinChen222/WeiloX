package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.Song
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.serialization.Serializable

/**
 * Canonical item type used by declarative plugin library sections, custom search tabs, and
 * declarative Home shelf sections.
 */
@Serializable
enum class PluginItemType(val wireValue: String) {
    SONG("song"),
    ALBUM("album"),
    ARTIST("artist"),
    PLAYLIST("playlist"),
    PODCAST("podcast"),
    PODCAST_EPISODE("podcast_episode"),
    ;

    fun toSearchType(): PluginSearchType = when (this) {
        SONG -> PluginSearchType.SONG
        ALBUM -> PluginSearchType.ALBUM
        ARTIST -> PluginSearchType.ARTIST
        PLAYLIST -> PluginSearchType.PLAYLIST
        PODCAST -> PluginSearchType.PODCAST
        PODCAST_EPISODE -> PluginSearchType.PODCAST_EPISODE
    }

    companion object {
        fun fromWireValue(raw: String?): PluginItemType? {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "song", "music", "track" -> SONG
                "album" -> ALBUM
                "artist", "singer" -> ARTIST
                "playlist", "sheet" -> PLAYLIST
                "podcast", "radio", "djradio", "show", "voicelist" -> PODCAST
                "podcast_episode", "episode", "voice", "program" -> PODCAST_EPISODE
                else -> entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }
            }
        }
    }
}

/**
 * Declarative custom Library section advertised by a plugin (`librarySections[]` or `getLibrarySections()`).
 */
@Serializable
data class PluginLibrarySectionSpec(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val icon: String = DEFAULT_ICON,
    val itemType: PluginItemType = PluginItemType.SONG,
    val requiresAuth: Boolean = false,
    val showInFavorites: Boolean = false,
    val supportsPlayAll: Boolean = true,
) {
    init {
        require(id.isNotBlank()) { "PluginLibrarySectionSpec id must not be blank" }
        require(title.isNotBlank()) { "PluginLibrarySectionSpec title must not be blank" }
    }

    val safeIcon: String
        get() = normalizeIconToken(icon)

    companion object {
        const val DEFAULT_ICON: String = "folder"
        const val MAX_SECTIONS_PER_PLUGIN: Int = 12

        val ALLOWED_ICON_TOKENS: Set<String> = setOf(
            "cloud",
            "radio",
            "mic",
            "headset",
            "disc",
            "music",
            "folder",
            "sparkles",
            "clock",
            "heart",
            "list",
            "star",
            "bookmark",
            "flame",
            "globe",
            "layers",
            "download",
        )

        val ALLOWED_HIDDEN_LIBRARY_CATEGORIES: Set<String> = setOf(
            "playlists",
            "favorites",
            "songs",
            "albums",
            "artists",
            "podcasts",
        )

        fun normalizeIconToken(raw: String?): String {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return if (cleaned in ALLOWED_ICON_TOKENS) cleaned else DEFAULT_ICON
        }
    }
}

/**
 * Declarative custom Search tab advertised by a plugin (`customSearchTabs[]` / `customSearchTypes[]`).
 */
@Serializable
data class PluginCustomSearchTab(
    val id: String,
    val title: String,
    val itemType: PluginItemType = PluginItemType.SONG,
) {
    init {
        require(id.isNotBlank()) { "PluginCustomSearchTab id must not be blank" }
        require(title.isNotBlank()) { "PluginCustomSearchTab title must not be blank" }
    }

    companion object {
        const val MAX_CUSTOM_SEARCH_TABS: Int = 6

        val RESERVED_BUILTIN_SEARCH_IDS: Set<String> = setOf(
            "music",
            "song",
            "track",
            "album",
            "artist",
            "singer",
            "sheet",
            "playlist",
            "podcast",
            "radio",
            "djradio",
            "show",
            "voicelist",
            "podcast_episode",
            "episode",
            "voice",
            "program",
        )

        fun isReservedBuiltInId(rawId: String): Boolean {
            val cleaned = rawId.trim().lowercase(Locale.ROOT)
            return cleaned in RESERVED_BUILTIN_SEARCH_IDS ||
                PluginSearchType.fromMusicFreeKey(cleaned) != null
        }
    }
}

/**
 * Paginated item payload returned by `getLibrarySectionItems(section, page)` for a custom Library
 * section declared by a plugin.
 */
data class PluginCustomSectionPage(
    val songs: ImmutableList<Song> = persistentListOf(),
    val albums: ImmutableList<Album> = persistentListOf(),
    val artists: ImmutableList<Artist> = persistentListOf(),
    val playlists: ImmutableList<Playlist> = persistentListOf(),
    val podcasts: ImmutableList<Podcast> = persistentListOf(),
    val isEnd: Boolean = true,
    val totalCount: Int? = null,
    val page: Int = 1,
) {
    init {
        require(page >= 1) { "PluginCustomSectionPage page must be >= 1" }
    }

    val isEmpty: Boolean
        get() = songs.isEmpty() &&
            albums.isEmpty() &&
            artists.isEmpty() &&
            playlists.isEmpty() &&
            podcasts.isEmpty()
}
