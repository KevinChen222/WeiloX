package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.Song
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.serialization.Serializable

/**
 * Entity categories supported by plugin search and artist-works queries.
 */
enum class PluginSearchType(val musicFreeKey: String) {
    SONG("music"),
    ALBUM("album"),
    ARTIST("artist"),
    PLAYLIST("sheet"),
    PODCAST("podcast"),
    PODCAST_EPISODE("podcast_episode"),
    ;

    companion object {
        fun fromMusicFreeKey(raw: String?): PluginSearchType? {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "music", "song", "track" -> SONG
                "album" -> ALBUM
                "artist", "singer" -> ARTIST
                "sheet", "playlist" -> PLAYLIST
                "podcast", "radio", "djradio", "show", "voicelist" -> PODCAST
                "podcast_episode", "episode", "voice", "program" -> PODCAST_EPISODE
                else -> entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }
            }
        }
    }
}

/**
 * Generic 1-based paginated catalog page returned by plugin browse/detail queries.
 */
data class PluginCatalogPage<T>(
    val items: ImmutableList<T> = persistentListOf(),
    val page: Int = 1,
    val isEnd: Boolean = true,
) {
    init {
        require(page >= 1) { "PluginCatalogPage page must be >= 1" }
    }
}

typealias PluginPageResult<T> = PluginCatalogPage<T>

/**
 * Paginated in-memory search result returned by a plugin source (never persisted into Room).
 */
data class PluginSearchResult(
    val query: String,
    val type: PluginSearchType,
    val page: Int = 1,
    val isEnd: Boolean = true,
    val songs: ImmutableList<Song> = persistentListOf(),
    val albums: ImmutableList<Album> = persistentListOf(),
    val artists: ImmutableList<Artist> = persistentListOf(),
    val playlists: ImmutableList<Playlist> = persistentListOf(),
    val podcasts: ImmutableList<Podcast> = persistentListOf(),
) {
    init {
        require(page >= 1) { "PluginSearchResult page must be >= 1" }
    }

    val isEmpty: Boolean
        get() = songs.isEmpty() &&
            albums.isEmpty() &&
            artists.isEmpty() &&
            playlists.isEmpty() &&
            podcasts.isEmpty()
}

typealias PluginSearchPage = PluginSearchResult

/**
 * Unified shelf card item produced by a plugin's Home feed, mapping 1:1 to Listen Now hero cards
 * and horizontal carousel items.
 */
sealed interface PluginShelfItem {
    val eyebrow: String?

    data class AlbumItem(
        val album: Album,
        override val eyebrow: String? = null,
    ) : PluginShelfItem

    data class PlaylistItem(
        val playlist: Playlist,
        override val eyebrow: String? = null,
        val subtitleOverride: String? = null,
    ) : PluginShelfItem

    data class PodcastItem(
        val podcast: Podcast,
        override val eyebrow: String? = null,
        val subtitleOverride: String? = null,
    ) : PluginShelfItem

    data class SongItem(
        val song: Song,
        override val eyebrow: String? = null,
        val subtitleOverride: String? = null,
    ) : PluginShelfItem

    data class ArtistItem(
        val artist: Artist,
        override val eyebrow: String? = null,
        val subtitleOverride: String? = null,
    ) : PluginShelfItem
}

/**
 * Named horizontal shelf section on the Listen Now ("主页") screen supplied by a plugin source.
 */
data class PluginHomeShelfSection(
    val id: String,
    val title: String,
    val items: ImmutableList<PluginShelfItem> = persistentListOf(),
    val subtitle: String? = null,
) {
    init {
        require(id.isNotBlank()) { "PluginHomeShelfSection id must not be blank" }
        require(title.isNotBlank()) { "PluginHomeShelfSection title must not be blank" }
    }

    val isEmpty: Boolean get() = items.isEmpty()
}

/**
 * Complete Home shelf payload produced by a plugin source for Listen Now hero cards and carousels.
 */
data class PluginHomeShelfFeed(
    val heroItems: ImmutableList<PluginShelfItem> = persistentListOf(),
    val sections: ImmutableList<PluginHomeShelfSection> = persistentListOf(),
    val dailyRecommendPlaylists: ImmutableList<Playlist> = persistentListOf(),
) {
    val isEmpty: Boolean
        get() = heroItems.isEmpty() && sections.all { it.isEmpty } && dailyRecommendPlaylists.isEmpty()
}

/**
 * Paginated album detail returned on-demand by a plugin source, including explicit pagination state
 * so callers can load subsequent track pages seamlessly.
 */
data class PluginAlbumDetail(
    val album: Album,
    val page: PluginCatalogPage<Song> = PluginCatalogPage(),
    val songsIsEnd: Boolean = page.isEnd,
    val songsNextPage: Int? = if (songsIsEnd) null else page.page + 1,
) {
    val songs: ImmutableList<Song> get() = page.items
    val isEnd: Boolean get() = songsIsEnd

    fun toAlbumWithSongs(): AlbumWithSongs = AlbumWithSongs(album = album, songs = page.items)
}

/**
 * Paginated playlist/sheet detail returned on-demand by a plugin source, including explicit
 * pagination state so callers can load subsequent track pages seamlessly.
 */
data class PluginPlaylistDetail(
    val playlist: Playlist,
    val page: PluginCatalogPage<Song> = PluginCatalogPage(),
    val songsIsEnd: Boolean = page.isEnd,
    val songsNextPage: Int? = if (songsIsEnd) null else page.page + 1,
) {
    val songs: ImmutableList<Song> get() = page.items
    val isEnd: Boolean get() = songsIsEnd

    fun toPlaylistWithSongs(): PlaylistWithSongs = PlaylistWithSongs(playlist = playlist, songs = page.items)
}

/**
 * Artist detail bundle returned on-demand by a plugin source, including explicit pagination state
 * for both discography albums and top/all songs so callers can load subsequent pages seamlessly.
 */
data class PluginArtistDetail(
    val artist: Artist,
    val songs: PluginCatalogPage<Song> = PluginCatalogPage(),
    val albums: PluginCatalogPage<Album> = PluginCatalogPage(),
    val albumsIsEnd: Boolean = albums.isEnd,
    val songsIsEnd: Boolean = songs.isEnd,
    val albumsNextPage: Int? = if (albumsIsEnd) null else albums.page + 1,
    val songsNextPage: Int? = if (songsIsEnd) null else songs.page + 1,
)

/**
 * Paginated podcast detail returned on-demand by a plugin source, bundling updated show metadata
 * with a page of podcast episodes mapped as [Song] items.
 */
data class PluginPodcastDetail(
    val podcast: Podcast,
    val episodes: ImmutableList<Song> = persistentListOf(),
    val isEnd: Boolean = true,
    val totalEpisodeCount: Int? = null,
    val page: Int = 1,
    val nextPage: Int? = if (isEnd) null else page + 1,
) {
    init {
        require(page >= 1) { "PluginPodcastDetail page must be >= 1" }
    }
}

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
 *
 * Covered by `compose_stability_config.conf` (`com.amplayer.navidrome.core.source.*`) as immutable.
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
 *
 * Covered by `compose_stability_config.conf` (`com.amplayer.navidrome.core.source.*`) as immutable.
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

/**
 * Single category tag for plugin recommended playlists.
 */
data class PluginRecommendTag(
    val id: String,
    val title: String,
) {
    init {
        require(id.isNotBlank()) { "PluginRecommendTag id must not be blank" }
        require(title.isNotBlank()) { "PluginRecommendTag title must not be blank" }
    }
}

/**
 * Named group of category tags returned by `getRecommendSheetTags`.
 */
data class PluginRecommendTagGroup(
    val title: String,
    val tags: ImmutableList<PluginRecommendTag> = persistentListOf(),
)

/**
 * Complete tag directory returned by `getRecommendSheetTags`.
 */
data class PluginRecommendTagGroups(
    val pinned: ImmutableList<PluginRecommendTag> = persistentListOf(),
    val groups: ImmutableList<PluginRecommendTagGroup> = persistentListOf(),
)

/**
 * Group of chart / top-list playlists returned by `getTopLists`.
 */
data class PluginTopListGroup(
    val title: String,
    val items: ImmutableList<Playlist> = persistentListOf(),
)

/**
 * Single timed word/syllable span inside a [PluginStructuredLyricLine] (millisecond timestamps).
 */
@Serializable
data class PluginStructuredLyricWord(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

/**
 * Single structured lyric line returned directly as JSON by a plugin's `getLyric` hook
 * (`{ lines: [{ start, end, text, translation, words: [{ start, end, text }] }] }`).
 */
@Serializable
data class PluginStructuredLyricLine(
    val startMs: Long,
    val endMs: Long = startMs,
    val text: String = "",
    val translation: String? = null,
    val words: List<PluginStructuredLyricWord> = emptyList(),
)

/**
 * Raw unparsed or structured lyric payloads returned by a plugin source so `:core:lyrics` can
 * normalize them with its unified `LyricsParserRegistry` and `LyricsInterludeInjector` without
 * coupling `:core:plugin-runtime` to Room or parsers.
 */
data class PluginRawLyrics(
    val rawLrc: String? = null,
    val translation: String? = null,
    val rawYrc: String? = null,
    val sourceLabel: String? = null,
    val lines: List<PluginStructuredLyricLine> = emptyList(),
) {
    val isEmpty: Boolean
        get() = rawLrc.isNullOrBlank() &&
            translation.isNullOrBlank() &&
            rawYrc.isNullOrBlank() &&
            lines.isEmpty()
}

/**
 * Narrow bridge implemented by `:core:plugin-runtime` and consumed by `:core:lyrics`'s
 * `PluginLyricsProvider` so `:core:plugin-runtime` stays 0-Room and cycle-free.
 */
interface PluginLyricsResolver {
    suspend fun fetchRawLyrics(song: Song): PluginRawLyrics?
}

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
) {
    init {
        require(title.isNotBlank()) { "PluginPlaylistCreateRequest title must not be blank" }
    }
}
