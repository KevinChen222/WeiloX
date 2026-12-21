package com.amplayer.navidrome.core.playback.auto

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.model.AppBrand
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.R
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import java.util.concurrent.ConcurrentHashMap

/**
 * Android Auto / WearOS MediaLibraryService browse & search tree.
 *
 * Hierarchy: `amplayer_root` -> `continue_listening` / `recent_albums` / `playlists` / `albums` / `starred`.
 */
@UnstableApi
class AndroidAutoMediaTree(
    private val serverRepository: ServerRepository,
    private val persistenceRepository: PlaybackPersistenceRepository,
    private val libraryRepository: LibraryRepository,
    private val subsonicApiClient: SubsonicApiClient,
    coverArtUrlProvider: CoverArtUrlProvider,
    private val context: Context? = null,
) {
    private val itemBuilder = AutoMediaItemBuilder(coverArtUrlProvider, context)
    private val resolvedSongs = ConcurrentHashMap<String, Song>()
    private val lastSearchResults = ConcurrentHashMap<String, List<MediaItem>>()

    fun buildRootItem(): MediaItem = itemBuilder.browsableCategory(
        id = ROOT_ID,
        title = AppBrand.NAME,
        mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
    )

    suspend fun getChildren(parentId: String, page: Int, pageSize: Int): List<MediaItem> {
        val safePage = page.coerceAtLeast(0)
        val safeSize = pageSize.coerceIn(1, MAX_PAGE_SIZE)

        if (parentId == ROOT_ID) {
            val categories = listOf(
                itemBuilder.browsableCategory(
                    CONTINUE_LISTENING_ID,
                    context?.getString(R.string.playback_auto_continue_listening) ?: "Continue Listening",
                    MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
                ),
                itemBuilder.browsableCategory(
                    RECENT_ALBUMS_ID,
                    context?.getString(R.string.playback_auto_recent_albums) ?: "Recent Albums",
                    MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS,
                ),
                itemBuilder.browsableCategory(
                    PLAYLISTS_ID,
                    context?.getString(R.string.playback_auto_playlists) ?: "Playlists",
                    MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                ),
                itemBuilder.browsableCategory(
                    ALBUMS_ID,
                    context?.getString(R.string.playback_auto_albums) ?: "Albums",
                    MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS,
                ),
                itemBuilder.browsableCategory(
                    STARRED_ID,
                    context?.getString(R.string.playback_auto_starred) ?: "Favorites",
                    MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                ),
            )
            return paginate(categories, safePage, safeSize)
        }

        val serverId = activeServerId() ?: return emptyList()
        return when {
            parentId == CONTINUE_LISTENING_ID -> {
                val songs = persistenceRepository
                    .observeRecentHistory(serverId, limit = (safePage + 1) * safeSize)
                    .firstOrNull().orEmpty()
                paginate(songs, safePage, safeSize).map { cacheAndBuildSong(serverId, it) }
            }

            parentId == RECENT_ALBUMS_ID -> {
                val albums = runSuspendCatching {
                    subsonicApiClient.getAlbumList2(serverId, AlbumListType.RECENT, safeSize, safePage * safeSize)
                }.getOrDefault(emptyList())
                albums.map { itemBuilder.toBrowsableAlbumItem(serverId, it) }
            }

            parentId == PLAYLISTS_ID -> {
                val playlists = libraryRepository.observePlaylists(serverId).firstOrNull().orEmpty()
                paginate(playlists, safePage, safeSize).map { itemBuilder.toBrowsablePlaylistItem(serverId, it) }
            }

            parentId == ALBUMS_ID -> {
                val albums = runSuspendCatching {
                    subsonicApiClient.getAlbumList2(
                        serverId, AlbumListType.ALPHABETICAL_BY_NAME, safeSize, safePage * safeSize,
                    )
                }.getOrDefault(emptyList())
                albums.map { itemBuilder.toBrowsableAlbumItem(serverId, it) }
            }

            parentId == STARRED_ID -> {
                val starredSongs = libraryRepository.observeStarred(serverId).firstOrNull()?.songs.orEmpty()
                paginate(starredSongs, safePage, safeSize).map { cacheAndBuildSong(serverId, it) }
            }

            parentId.startsWith(ALBUM_PREFIX) -> {
                val albumId = parentId.removePrefix(ALBUM_PREFIX)
                val local = libraryRepository.observeAlbumDetail(serverId, albumId).firstOrNull()
                val songs = local?.songs?.takeIf { it.isNotEmpty() }
                    ?: runSuspendCatching { libraryRepository.refreshAlbumDetail(serverId, albumId).getOrNull()?.songs }
                        .getOrNull().orEmpty()
                paginate(songs, safePage, safeSize).map { cacheAndBuildSong(serverId, it) }
            }

            parentId.startsWith(PLAYLIST_PREFIX) -> {
                val playlistId = parentId.removePrefix(PLAYLIST_PREFIX)
                val local = libraryRepository.observePlaylistDetail(serverId, playlistId).firstOrNull()
                val songs = local?.songs?.takeIf { it.isNotEmpty() }
                    ?: runSuspendCatching { libraryRepository.refreshPlaylistDetail(serverId, playlistId).getOrNull()?.songs }
                        .getOrNull().orEmpty()
                paginate(songs, safePage, safeSize).map { cacheAndBuildSong(serverId, it) }
            }

            else -> emptyList()
        }
    }

    suspend fun getItem(mediaId: String): MediaItem? {
        if (mediaId == ROOT_ID) return buildRootItem()
        if (mediaId in ROOT_CATEGORIES) {
            return getChildren(ROOT_ID, 0, ROOT_CATEGORIES.size).firstOrNull { it.mediaId == mediaId }
        }
        val serverId = activeServerId() ?: return null
        return when {
            mediaId.startsWith(SONG_PREFIX) -> {
                val songId = mediaId.removePrefix(SONG_PREFIX)
                val song = resolvedSongs[songId]
                    ?: persistenceRepository.observeRecentHistory(serverId, 100)
                        .firstOrNull()?.firstOrNull { it.id == songId }
                    ?: libraryRepository.observeStarred(serverId)
                        .firstOrNull()?.songs?.firstOrNull { it.id == songId }
                song?.let { cacheAndBuildSong(serverId, it) }
            }

            mediaId.startsWith(ALBUM_PREFIX) -> {
                val albumId = mediaId.removePrefix(ALBUM_PREFIX)
                val detail = libraryRepository.observeAlbumDetail(serverId, albumId).firstOrNull()
                    ?: runSuspendCatching { libraryRepository.refreshAlbumDetail(serverId, albumId).getOrNull() }.getOrNull()
                detail?.album?.let { itemBuilder.toBrowsableAlbumItem(serverId, it) }
            }

            mediaId.startsWith(PLAYLIST_PREFIX) -> {
                val playlistId = mediaId.removePrefix(PLAYLIST_PREFIX)
                val detail = libraryRepository.observePlaylistDetail(serverId, playlistId).firstOrNull()
                    ?: runSuspendCatching { libraryRepository.refreshPlaylistDetail(serverId, playlistId).getOrNull() }.getOrNull()
                detail?.playlist?.let { itemBuilder.toBrowsablePlaylistItem(serverId, it) }
            }

            else -> null
        }
    }

    suspend fun search(query: String): Int {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return 0
        val serverId = activeServerId() ?: return 0

        val remote = runSuspendCatching {
            subsonicApiClient.search3(serverId, trimmed, artistCount = 0, albumCount = 10, songCount = 30)
        }.getOrNull()

        val items = if (remote != null) {
            buildList {
                remote.songs.forEach { add(cacheAndBuildSong(serverId, it)) }
                remote.albums.forEach { add(itemBuilder.toBrowsableAlbumItem(serverId, it)) }
            }
        } else {
            val offline = libraryRepository.search(
                serverId = serverId,
                queryFlow = flowOf(trimmed),
                offlineOnly = true,
            ).firstOrNull()?.results
            buildList {
                offline?.songs.orEmpty().forEach { add(cacheAndBuildSong(serverId, it)) }
                offline?.albums.orEmpty().forEach { add(itemBuilder.toBrowsableAlbumItem(serverId, it)) }
            }
        }

        lastSearchResults[trimmed] = items
        return items.size
    }

    suspend fun getSearchResult(query: String, page: Int, pageSize: Int): List<MediaItem> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (!lastSearchResults.containsKey(trimmed)) {
            search(trimmed)
        }
        return paginate(lastSearchResults[trimmed].orEmpty(), page.coerceAtLeast(0), pageSize.coerceIn(1, MAX_PAGE_SIZE))
    }

    fun findResolvedSong(mediaId: String): Song? {
        val songId = mediaId.removePrefix(SONG_PREFIX)
        return resolvedSongs[songId]
    }

    private suspend fun cacheAndBuildSong(serverId: ServerId, song: Song): MediaItem {
        resolvedSongs[song.id] = song
        return itemBuilder.toPlayableSongItem(serverId, song)
    }

    private suspend fun activeServerId(): ServerId? =
        serverRepository.activeServer.firstOrNull()?.id

    private fun <T> paginate(list: List<T>, page: Int, pageSize: Int): List<T> {
        val from = page * pageSize
        if (from >= list.size) return emptyList()
        return list.subList(from, (from + pageSize).coerceAtMost(list.size))
    }

    companion object {
        const val ROOT_ID: String = "amplayer_root"
        const val CONTINUE_LISTENING_ID: String = "continue_listening"
        const val RECENT_ALBUMS_ID: String = "recent_albums"
        const val PLAYLISTS_ID: String = "playlists"
        const val ALBUMS_ID: String = "albums"
        const val STARRED_ID: String = "starred"

        const val SONG_PREFIX: String = "song:"
        const val ALBUM_PREFIX: String = "album:"
        const val PLAYLIST_PREFIX: String = "playlist:"

        private const val MAX_PAGE_SIZE: Int = 50
        private val ROOT_CATEGORIES: Set<String> = setOf(
            CONTINUE_LISTENING_ID, RECENT_ALBUMS_ID, PLAYLISTS_ID, ALBUMS_ID, STARRED_ID,
        )
    }
}
