package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * Target entity bucket for paginated full-catalog synchronization via [CatalogSyncFacet.syncCatalogPage].
 */
enum class CatalogSyncScope(val wireKey: String) {
    ARTISTS("artists"),
    ALBUMS("albums"),
    SONGS("songs"),
    PLAYLISTS("playlists"),
    STARRED("starred"),
    ALBUM_LIST("albumList"),
    ;

    companion object {
        fun fromWireKey(raw: String?): CatalogSyncScope? {
            val norm = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return when (norm) {
                "artists", "artist" -> ARTISTS
                "albums", "album" -> ALBUMS
                "songs", "song", "tracks" -> SONGS
                "playlists", "playlist", "sheets" -> PLAYLISTS
                "starred", "favorites", "liked" -> STARRED
                "albumlist", "album_list" -> ALBUM_LIST
                else -> entries.firstOrNull { it.name.equals(norm, ignoreCase = true) }
            }
        }
    }
}

/**
 * Cursor-paginated catalog synchronization query forwarded to `syncCatalogPage`.
 */
data class CatalogSyncPageRequest(
    val scope: CatalogSyncScope,
    val cursor: String? = null,
    val limit: Int = DEFAULT_PAGE_LIMIT,
    val musicFolderId: String? = null,
    val albumListType: AlbumListType? = null,
    val genre: String? = null,
    val fromYear: Int? = null,
    val toYear: Int? = null,
    val background: Boolean = false,
) {
    val clampedLimit: Int get() = limit.coerceIn(1, MAX_PAGE_LIMIT)

    companion object {
        const val DEFAULT_PAGE_LIMIT: Int = 250
        const val MAX_PAGE_LIMIT: Int = 500
    }
}

/**
 * Single normalized page returned by [CatalogSyncFacet.syncCatalogPage].
 */
data class CatalogSyncPageResult(
    val scope: CatalogSyncScope,
    val songs: ImmutableList<Song> = persistentListOf(),
    val albums: ImmutableList<Album> = persistentListOf(),
    val artists: ImmutableList<Artist> = persistentListOf(),
    val playlists: ImmutableList<Playlist> = persistentListOf(),
    val starred: StarredItems? = null,
    val nextCursor: String? = null,
    val isEnd: Boolean = true,
    val totalCount: Int? = null,
    val serverModifiedEpochMs: Long? = null,
) {
    val itemCount: Int
        get() = songs.size + albums.size + artists.size + playlists.size +
            (starred?.let { it.songs.size + it.albums.size + it.artists.size } ?: 0)
}

/**
 * Capability-gated full catalog mirror facet. Only sources advertising
 * `SourceCapabilities.supportsFullCatalogSync == true` implement this facet and are permitted
 * to mirror host-sanitized entities into Room (`amplayer_navidrome.db`).
 * Ordinary streaming plugins keep `supportsFullCatalogSync == false` and perform 0 Room writes.
 */
interface CatalogSyncFacet {
    suspend fun getMusicFolders(): Result<ImmutableList<MusicFolder>> =
        Result.failure(UnsupportedOperationException("getMusicFolders is not supported"))

    suspend fun getGenres(): Result<ImmutableList<Genre>> =
        Result.failure(UnsupportedOperationException("getGenres is not supported"))

    suspend fun syncCatalogPage(request: CatalogSyncPageRequest): Result<CatalogSyncPageResult> =
        Result.failure(UnsupportedOperationException("syncCatalogPage is not supported"))
}
