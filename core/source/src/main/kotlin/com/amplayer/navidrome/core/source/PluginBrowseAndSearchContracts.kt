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
import kotlinx.collections.immutable.persistentListOf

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
 * Optional presentation hint advertised by a plugin on a declarative Home shelf section.
 *
 * The host treats this as an advisory hint combined with actual item metadata; unknown wire values
 * always normalize cleanly to [AUTO].
 */
enum class PluginHomeSectionDisplayStyle(val wireValue: String) {
    AUTO("auto"),
    SQUARE_RAIL("square_rail"),
    PORTRAIT_EDITORIAL("portrait_editorial"),
    ;

    companion object {
        fun fromWireValue(raw: String?): PluginHomeSectionDisplayStyle {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return AUTO
            return when (cleaned) {
                "auto", "default" -> AUTO
                "square", "square_rail", "rail", "carousel" -> SQUARE_RAIL
                "portrait", "editorial", "portrait_editorial", "portrait_card" -> PORTRAIT_EDITORIAL
                else -> entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) } ?: AUTO
            }
        }
    }
}

/**
 * Optional source-attribution header metadata for a plugin Home shelf section (for example,
 * "More Like / Voicenotes" with a 40x40 artwork thumbnail and clickable destination).
 */
data class PluginSectionAttribution(
    val label: String,
    val title: String,
    val coverArtId: String? = null,
    val targetType: PluginItemType? = null,
    val targetId: String? = null,
) {
    init {
        require(label.isNotBlank()) { "PluginSectionAttribution label must not be blank" }
        require(title.isNotBlank()) { "PluginSectionAttribution title must not be blank" }
    }

    val hasDestination: Boolean
        get() = targetType != null && !targetId.isNullOrBlank()
}

/**
 * Unified shelf card item produced by a plugin's Home feed, mapping 1:1 to Listen Now hero cards
 * and horizontal carousel items.
 */
sealed interface PluginShelfItem {
    val eyebrow: String?
    val isExplicit: Boolean get() = false

    data class AlbumItem(
        val album: Album,
        override val eyebrow: String? = null,
        override val isExplicit: Boolean = false,
    ) : PluginShelfItem

    data class PlaylistItem(
        val playlist: Playlist,
        override val eyebrow: String? = null,
        val subtitleOverride: String? = null,
        override val isExplicit: Boolean = false,
    ) : PluginShelfItem

    data class PodcastItem(
        val podcast: Podcast,
        override val eyebrow: String? = null,
        val subtitleOverride: String? = null,
        override val isExplicit: Boolean = false,
    ) : PluginShelfItem

    data class SongItem(
        val song: Song,
        override val eyebrow: String? = null,
        val subtitleOverride: String? = null,
        override val isExplicit: Boolean = song.isExplicit,
    ) : PluginShelfItem

    data class ArtistItem(
        val artist: Artist,
        override val eyebrow: String? = null,
        val subtitleOverride: String? = null,
        override val isExplicit: Boolean = false,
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
    val displayStyle: PluginHomeSectionDisplayStyle = PluginHomeSectionDisplayStyle.AUTO,
    val attribution: PluginSectionAttribution? = null,
    val hasMore: Boolean = false,
    val seeAllTargetId: String? = null,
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
 * Paginated album detail returned on-demand by a plugin source.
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
 * Paginated playlist/sheet detail returned on-demand by a plugin source.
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
 * Artist detail bundle returned on-demand by a plugin source.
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
 * Paginated podcast detail returned on-demand by a plugin source.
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
