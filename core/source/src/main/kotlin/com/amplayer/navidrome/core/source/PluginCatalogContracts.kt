package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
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
    ;

    companion object {
        fun fromMusicFreeKey(raw: String?): PluginSearchType? {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "music", "song", "track" -> SONG
                "album" -> ALBUM
                "artist", "singer" -> ARTIST
                "sheet", "playlist" -> PLAYLIST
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
) {
    init {
        require(page >= 1) { "PluginSearchResult page must be >= 1" }
    }

    val isEmpty: Boolean
        get() = songs.isEmpty() && albums.isEmpty() && artists.isEmpty() && playlists.isEmpty()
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
}

/**
 * Named horizontal shelf section on the Listen Now ("主页") screen supplied by a plugin source.
 */
data class PluginHomeShelfSection(
    val id: String,
    val title: String,
    val items: ImmutableList<PluginShelfItem> = persistentListOf(),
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
    ;

    companion object {
        fun fromWireKey(raw: String?): PluginCollectionType? {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when (cleaned) {
                "sheet", "playlist" -> PLAYLIST
                "album" -> ALBUM
                "artist", "singer" -> ARTIST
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
