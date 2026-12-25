package com.amplayer.navidrome.core.playback.auto

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AppBrand
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.network.CoverArtUrlProvider
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.playback.R
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.SourceRegistry
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf

/**
 * Android Auto / WearOS MediaLibraryService browse & search tree.
 *
 * Hierarchy: `amplayer_root` -> `continue_listening` / `recent_albums` / `playlists` / `albums` / `starred`.
 * Reads from [LibraryRepository] for local-folder and `supportsFullCatalogSync` libraries, and
 * delegates to [SourceRegistry] for online-only plugins.
 */
@UnstableApi
class AndroidAutoMediaTree(
    private val serverRepository: ServerRepository,
    private val persistenceRepository: PlaybackPersistenceRepository,
    private val libraryRepository: LibraryRepository,
    private val sourceRegistry: SourceRegistry? = null,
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
        val useRoom = usesRoomCatalog(serverId)
        val limit = (safePage + 1) * safeSize
        return when {
            parentId == CONTINUE_LISTENING_ID -> {
                val songs = persistenceRepository
                    .observeRecentHistory(serverId, limit = limit)
                    .firstOrNull().orEmpty()
                paginate(songs, safePage, safeSize).map { cacheAndBuildSong(serverId, it) }
            }

            parentId == RECENT_ALBUMS_ID -> {
                val albums = loadAlbums(serverId, AlbumListType.RECENT, useRoom, safePage, safeSize, limit)
                albums.map { itemBuilder.toBrowsableAlbumItem(serverId, it) }
            }

            parentId == PLAYLISTS_ID -> {
                val playlists = if (useRoom) {
                    paginate(libraryRepository.observePlaylists(serverId).firstOrNull().orEmpty(), safePage, safeSize)
                } else {
                    val caps = sourceRegistry?.capabilitiesFor(serverId)
                    if (caps?.supportsUserPlaylists == true) {
                        runSuspendCatching {
                            sourceRegistry.getUserPlaylists(serverId, page = safePage + 1).getOrNull()?.let { result ->
                                listOfNotNull(result.likedPlaylist) + result.created + result.subscribed
                            }.orEmpty()
                        }.getOrDefault(emptyList())
                    } else {
                        emptyList()
                    }
                }
                playlists.map { itemBuilder.toBrowsablePlaylistItem(serverId, it) }
            }

            parentId == ALBUMS_ID -> {
                val albums = loadAlbums(serverId, AlbumListType.ALPHABETICAL_BY_NAME, useRoom, safePage, safeSize, limit)
                albums.map { itemBuilder.toBrowsableAlbumItem(serverId, it) }
            }

            parentId == STARRED_ID -> {
                val starredSongs = if (useRoom) {
                    paginate(libraryRepository.observeStarred(serverId).firstOrNull()?.songs.orEmpty(), safePage, safeSize)
                } else {
                    val caps = sourceRegistry?.capabilitiesFor(serverId)
                    if (caps?.supportsUserLikedSongs == true) {
                        runSuspendCatching {
                            sourceRegistry.getUserLikedSongs(serverId, page = safePage + 1).getOrNull()?.items.orEmpty()
                        }.getOrDefault(emptyList())
                    } else {
                        emptyList()
                    }
                }
                starredSongs.map { cacheAndBuildSong(serverId, it) }
            }

            parentId.startsWith(ALBUM_PREFIX) -> {
                val albumId = parentId.removePrefix(ALBUM_PREFIX)
                val songs = if (useRoom) {
                    val local = libraryRepository.observeAlbumDetail(serverId, albumId).firstOrNull()
                    local?.songs?.takeIf { it.isNotEmpty() }
                        ?: runSuspendCatching { libraryRepository.refreshAlbumDetail(serverId, albumId).getOrNull()?.songs }
                            .getOrNull().orEmpty()
                } else {
                    runSuspendCatching {
                        sourceRegistry?.getAlbumDetail(
                            serverId = serverId,
                            album = Album(id = albumId, serverId = serverId, title = albumId, displayArtist = ""),
                            page = safePage + 1,
                        )?.getOrNull()?.songs.orEmpty()
                    }.getOrDefault(emptyList())
                }
                val pageItems = if (useRoom) paginate(songs, safePage, safeSize) else songs.take(safeSize)
                pageItems.map { cacheAndBuildSong(serverId, it) }
            }

            parentId.startsWith(PLAYLIST_PREFIX) -> {
                val playlistId = parentId.removePrefix(PLAYLIST_PREFIX)
                val songs = if (useRoom) {
                    val local = libraryRepository.observePlaylistDetail(serverId, playlistId).firstOrNull()
                    local?.songs?.takeIf { it.isNotEmpty() }
                        ?: runSuspendCatching { libraryRepository.refreshPlaylistDetail(serverId, playlistId).getOrNull()?.songs }
                            .getOrNull().orEmpty()
                } else {
                    runSuspendCatching {
                        sourceRegistry?.getPlaylistDetail(
                            serverId = serverId,
                            playlist = Playlist(id = playlistId, serverId = serverId, name = playlistId),
                            page = safePage + 1,
                        )?.getOrNull()?.songs.orEmpty()
                    }.getOrDefault(emptyList())
                }
                val pageItems = if (useRoom) paginate(songs, safePage, safeSize) else songs.take(safeSize)
                pageItems.map { cacheAndBuildSong(serverId, it) }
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
        val useRoom = usesRoomCatalog(serverId)
        return when {
            mediaId.startsWith(SONG_PREFIX) -> {
                val songId = mediaId.removePrefix(SONG_PREFIX)
                val song = resolvedSongs[songId]
                    ?: persistenceRepository.observeRecentHistory(serverId, 100)
                        .firstOrNull()?.firstOrNull { it.id == songId }
                    ?: if (useRoom) {
                        libraryRepository.observeStarred(serverId)
                            .firstOrNull()?.songs?.firstOrNull { it.id == songId }
                    } else {
                        null
                    }
                song?.let { cacheAndBuildSong(serverId, it) }
            }

            mediaId.startsWith(ALBUM_PREFIX) -> {
                val albumId = mediaId.removePrefix(ALBUM_PREFIX)
                val album = if (useRoom) {
                    val detail = libraryRepository.observeAlbumDetail(serverId, albumId).firstOrNull()
                        ?: runSuspendCatching { libraryRepository.refreshAlbumDetail(serverId, albumId).getOrNull() }.getOrNull()
                    detail?.album
                } else {
                    runSuspendCatching {
                        sourceRegistry?.getAlbumDetail(
                            serverId = serverId,
                            album = Album(id = albumId, serverId = serverId, title = albumId, displayArtist = ""),
                        )?.getOrNull()?.album
                    }.getOrNull()
                }
                album?.let { itemBuilder.toBrowsableAlbumItem(serverId, it) }
            }

            mediaId.startsWith(PLAYLIST_PREFIX) -> {
                val playlistId = mediaId.removePrefix(PLAYLIST_PREFIX)
                val playlist = if (useRoom) {
                    val detail = libraryRepository.observePlaylistDetail(serverId, playlistId).firstOrNull()
                        ?: runSuspendCatching { libraryRepository.refreshPlaylistDetail(serverId, playlistId).getOrNull() }.getOrNull()
                    detail?.playlist
                } else {
                    runSuspendCatching {
                        sourceRegistry?.getPlaylistDetail(
                            serverId = serverId,
                            playlist = Playlist(id = playlistId, serverId = serverId, name = playlistId),
                        )?.getOrNull()?.playlist
                    }.getOrNull()
                }
                playlist?.let { itemBuilder.toBrowsablePlaylistItem(serverId, it) }
            }

            else -> null
        }
    }

    suspend fun search(query: String): Int {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return 0
        val serverId = activeServerId() ?: return 0

        val items = if (usesRoomCatalog(serverId)) {
            val result = runSuspendCatching {
                libraryRepository.search(
                    serverId = serverId,
                    queryFlow = flowOf(trimmed),
                    offlineOnly = false,
                ).firstOrNull()?.results
            }.getOrNull()
            buildList {
                result?.songs.orEmpty().take(30).forEach { add(cacheAndBuildSong(serverId, it)) }
                result?.albums.orEmpty().take(10).forEach { add(itemBuilder.toBrowsableAlbumItem(serverId, it)) }
            }
        } else {
            val registry = sourceRegistry
            val songs = if (registry?.capabilitiesFor(serverId)?.supportsSearch == true) {
                runSuspendCatching {
                    registry.search(serverId, trimmed, PluginSearchType.SONG, page = 1).getOrNull()?.songs.orEmpty()
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val albums = if (registry?.capabilitiesFor(serverId)?.supportsSearch == true) {
                runSuspendCatching {
                    registry.search(serverId, trimmed, PluginSearchType.ALBUM, page = 1).getOrNull()?.albums.orEmpty()
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            buildList {
                songs.take(30).forEach { add(cacheAndBuildSong(serverId, it)) }
                albums.take(10).forEach { add(itemBuilder.toBrowsableAlbumItem(serverId, it)) }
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

    private suspend fun loadAlbums(
        serverId: ServerId,
        type: AlbumListType,
        useRoom: Boolean,
        page: Int,
        pageSize: Int,
        limit: Int,
    ): List<Album> {
        if (useRoom) {
            val list = if (serverId.isLocalFolderId) {
                runSuspendCatching { libraryRepository.loadLocalAlbums(serverId, type, limit) }.getOrDefault(emptyList())
            } else {
                runSuspendCatching {
                    libraryRepository.loadHomeAlbumsIfStale(serverId, type, null, limit).getOrNull()
                }.getOrNull()?.takeIf { it.isNotEmpty() }
                    ?: runSuspendCatching {
                        libraryRepository.loadCachedHomeAlbums(serverId, type, null, limit)
                    }.getOrDefault(emptyList())
            }
            return paginate(list, page, pageSize)
        }
        val registry = sourceRegistry ?: return emptyList()
        val caps = registry.capabilitiesFor(serverId) ?: return emptyList()
        if (type == AlbumListType.RECENT && caps.supportsHomeFeed) {
            val feedAlbums = runSuspendCatching {
                val feed = registry.loadHomeFeed(serverId).getOrNull()
                val allItems = feed?.heroItems.orEmpty() + feed?.sections.orEmpty().flatMap { it.items }
                allItems.filterIsInstance<PluginShelfItem.AlbumItem>().map { it.album }
            }.getOrDefault(emptyList())
            if (feedAlbums.isNotEmpty()) return paginate(feedAlbums, page, pageSize)
        }
        if (caps.supportsUserSavedAlbums) {
            return runSuspendCatching {
                registry.getUserSavedAlbums(serverId, page = page + 1).getOrNull()?.items.orEmpty()
            }.getOrDefault(emptyList())
        }
        return emptyList()
    }

    private fun usesRoomCatalog(serverId: ServerId): Boolean =
        serverId.isLocalFolderId || sourceRegistry?.capabilitiesFor(serverId)?.supportsFullCatalogSync == true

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
