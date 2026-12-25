package com.amplayer.navidrome.automation.ui

import com.amplayer.navidrome.core.automation.navigation.UiChildItem
import com.amplayer.navidrome.core.automation.spi.UiChildrenPage
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import kotlinx.coroutines.flow.first

internal class AppUiAutomationChildrenProvider(
    private val playbackController: PlaybackController,
    private val registry: UiAutomationRegistry? = null,
    private val libraryRepository: LibraryRepository? = null,
    private val sourceRegistry: SourceRegistry? = null,
) {
    private data class ChildrenSourceResult(
        val loading: Boolean,
        val items: List<UiChildItem>,
        val knownTotalCount: Int? = null,
        val isPartial: Boolean = false,
    )

    suspend fun listChildren(
        bindings: AppShellAutomationBindings?,
        parentId: String,
        params: Map<String, String>,
    ): UiChildrenPage {
        val offset = params["cursor"]?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val limit = (params["limit"]?.trim()?.toIntOrNull() ?: DEFAULT_PAGE_SIZE)
            .coerceIn(1, MAX_PAGE_SIZE)
        val source = when (parentId.trim()) {
            "player.queue.item" -> buildQueueChildren()
            "settings.licenses" -> buildLicenseChildren()
            "plugin.library.section" -> bindings?.let(::buildPluginSectionChildren)
                ?: ChildrenSourceResult(loading = false, items = emptyList())
            "plugin.library.section.item" -> bindings?.let { buildPluginSectionItemChildren(it, params) }
                ?: ChildrenSourceResult(loading = false, items = emptyList())
            "library.playlists" -> bindings?.let { buildPlaylistChildren(it) }
                ?: ChildrenSourceResult(loading = false, items = emptyList())
            "library.playlist.track" -> bindings?.let { buildPlaylistTrackChildren(it, params) }
                ?: ChildrenSourceResult(loading = false, items = emptyList())
            "library.albums" -> bindings?.let { buildAlbumChildren(it) }
                ?: ChildrenSourceResult(loading = false, items = emptyList())
            "library.artists" -> bindings?.let { buildArtistChildren(it) }
                ?: ChildrenSourceResult(loading = false, items = emptyList())
            "library.songs" -> bindings?.let { buildSongChildren(it) }
                ?: ChildrenSourceResult(loading = false, items = emptyList())
            else -> ChildrenSourceResult(loading = false, items = emptyList())
        }
        val allItems = source.items
        val slice = if (offset >= allItems.size) {
            emptyList()
        } else {
            allItems.subList(offset, minOf(offset + limit, allItems.size))
        }
        val nextOffset = offset + slice.size
        val nextCursor = if (nextOffset < allItems.size) nextOffset.toString() else null
        val totalCount = maxOf(allItems.size, source.knownTotalCount ?: allItems.size)
        val partial = source.isPartial || totalCount > allItems.size
        return UiChildrenPage(
            loading = source.loading,
            nextCursor = nextCursor,
            items = slice,
            totalCount = totalCount,
            cachedCount = allItems.size,
            isPartial = partial,
        )
    }

    private fun buildPluginSectionChildren(bindings: AppShellAutomationBindings): ChildrenSourceResult {
        val state = bindings.libraryBrowseViewModel.pluginLibraryState.value
        val items = state.librarySections.mapIndexed { idx, spec ->
            UiChildItem(
                id = spec.id,
                entryId = spec.id,
                title = spec.title,
                subtitle = spec.subtitle,
                occurrence = 1,
                targetId = "plugin.library.section",
                params = mapOf("sectionId" to spec.id, "index" to idx.toString()),
            )
        }
        return ChildrenSourceResult(loading = false, items = items)
    }

    private fun buildPluginSectionItemChildren(
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
    ): ChildrenSourceResult {
        val state = bindings.libraryBrowseViewModel.pluginLibraryState.value
        val activeSectionId = ((bindings.navState.currentRoute as? BrowseRoute.LibrarySub)?.page
            as? LibrarySubPage.CUSTOM_SECTION)?.sectionId
        val sectionId = params["sectionId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: activeSectionId
            ?: state.librarySections.firstOrNull()?.id
            ?: return ChildrenSourceResult(false, emptyList())
        val spec = state.librarySections.firstOrNull { it.id == sectionId } ?: return ChildrenSourceResult(false, emptyList())
        val sectionState = state.customSections[sectionId] ?: return ChildrenSourceResult(false, emptyList())
        val raw: List<Triple<String, String, String?>> = when (spec.itemType) {
            PluginItemType.SONG, PluginItemType.PODCAST_EPISODE ->
                sectionState.songs.map { Triple(it.id, it.title, it.displayArtist.takeIf { a -> a.isNotBlank() }) }
            PluginItemType.ALBUM -> sectionState.albums.map { Triple(it.id, it.title, it.displayArtist.takeIf { a -> a.isNotBlank() }) }
            PluginItemType.ARTIST -> sectionState.artists.map { Triple(it.id, it.name, null) }
            PluginItemType.PLAYLIST -> sectionState.playlists.map { Triple(it.id, it.name, null) }
            PluginItemType.PODCAST -> sectionState.podcasts.map { Triple(it.id, it.title, it.host.takeIf { h -> h.isNotBlank() }) }
        }
        val counts = HashMap<String, Int>()
        val items = raw.mapIndexed { idx, (id, title, subtitle) ->
            val occ = (counts[id] ?: 0) + 1
            counts[id] = occ
            val entryId = pluginSectionItemEntryId(idx, id)
            UiChildItem(
                id = id,
                entryId = entryId,
                title = title,
                subtitle = subtitle,
                occurrence = occ,
                targetId = "plugin.library.section.item",
                params = mapOf(
                    "sectionId" to sectionId,
                    "itemId" to id,
                    "entryId" to entryId,
                    "occurrence" to occ.toString(),
                ),
            )
        }
        return ChildrenSourceResult(
            loading = sectionState.isLoading,
            items = items,
            knownTotalCount = sectionState.totalCount,
            isPartial = !sectionState.isEnd || (sectionState.totalCount != null && sectionState.totalCount > items.size),
        )
    }

    private suspend fun buildPlaylistChildren(bindings: AppShellAutomationBindings): ChildrenSourceResult {
        val activeServer = bindings.serverSessionViewModel.activeServer.value
        val useRoom = supportsFullCatalogSyncForActiveServer(bindings, sourceRegistry)
        val playlists: List<Playlist> = if (useRoom && activeServer != null) {
            val fromVm = bindings.libraryBrowseViewModel.libraryPlaylists.value
            val fromRoom = if (fromVm.isNotEmpty()) {
                fromVm
            } else {
                loadRoomPlaylists(libraryRepository, activeServer)
            }
            if (fromRoom.isNotEmpty()) fromRoom else collectAllPlaylists(bindings, sourceRegistry)
        } else {
            collectAllPlaylists(bindings, sourceRegistry)
        }
        val loading = !useRoom &&
            activeServer?.isPlugin == true &&
            bindings.libraryBrowseViewModel.pluginLibraryState.value.isLoadingPlaylists
        val items = playlists.mapIndexed { idx, playlist ->
            UiChildItem(
                id = playlist.id,
                entryId = playlist.id,
                title = playlist.name,
                subtitle = "${playlist.songCount}",
                occurrence = 1,
                targetId = "library.playlist.detail",
                params = mapOf("playlistId" to playlist.id, "index" to idx.toString()),
            )
        }
        return ChildrenSourceResult(loading = loading, items = items)
    }

    private fun buildPlaylistTrackChildren(
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
    ): ChildrenSourceResult {
        val (playlistId, songs) = resolveCurrentPlaylistSongs(bindings, params["playlistId"])
        val serverId = bindings.libraryBrowseViewModel.activeServerId
        val routeState = if (serverId != null && playlistId != null) {
            bindings.libraryBrowseViewModel.observePlaylistRouteState(serverId, playlistId).value
        } else {
            null
        }
        val loading = routeState?.isLoading == true
        val knownTotal = routeState?.detail?.playlist?.songCount?.takeIf { it > 0 }
            ?: collectAllPlaylists(bindings, sourceRegistry).firstOrNull { it.id == playlistId }?.songCount?.takeIf { it > 0 }
        val counts = HashMap<String, Int>()
        val items = songs.mapIndexed { idx, song ->
            val occ = (counts[song.id] ?: 0) + 1
            counts[song.id] = occ
            val entryId = playlistTrackEntryId(idx, song.id)
            UiChildItem(
                id = song.id,
                entryId = entryId,
                title = song.title,
                subtitle = song.displayArtist.takeIf { it.isNotBlank() },
                occurrence = occ,
                targetId = "library.playlist.track",
                params = buildMap {
                    if (playlistId != null) put("playlistId", playlistId)
                    put("trackId", song.id)
                    put("entryId", entryId)
                    put("occurrence", occ.toString())
                },
            )
        }
        return ChildrenSourceResult(
            loading = loading,
            items = items,
            knownTotalCount = knownTotal,
            isPartial = knownTotal != null && knownTotal > items.size,
        )
    }

    private suspend fun buildAlbumChildren(bindings: AppShellAutomationBindings): ChildrenSourceResult {
        val vm = bindings.libraryBrowseViewModel
        val activeServer = bindings.serverSessionViewModel.activeServer.value
        val useRoom = supportsFullCatalogSyncForActiveServer(bindings, sourceRegistry)
        val (albums, knownTotal) = if (!useRoom) {
            vm.pluginLibraryState.value.savedAlbums to null
        } else if (activeServer != null) {
            val roomAlbums = loadRoomAlbums(libraryRepository, activeServer)
            val effectiveAlbums = roomAlbums.ifEmpty { vm.listenNowSections.value.newestAlbums }
            val count = queryRoomAlbumCount(libraryRepository, activeServer)
                ?: vm.realAlbumCount.value.takeIf { it > 0 }
                ?: vm.libraryCounts.value.albumCount.takeIf { it > 0 }
            effectiveAlbums to count
        } else {
            vm.listenNowSections.value.newestAlbums to null
        }
        val items = albums.mapIndexed { idx, album ->
            UiChildItem(
                id = album.id,
                entryId = album.id,
                title = album.title,
                subtitle = album.displayArtist.takeIf { it.isNotBlank() },
                occurrence = 1,
                targetId = "library.album.detail",
                params = mapOf("albumId" to album.id, "index" to idx.toString()),
            )
        }
        return ChildrenSourceResult(
            loading = false,
            items = items,
            knownTotalCount = knownTotal,
            isPartial = knownTotal != null && knownTotal > items.size,
        )
    }

    private suspend fun buildArtistChildren(bindings: AppShellAutomationBindings): ChildrenSourceResult {
        val vm = bindings.libraryBrowseViewModel
        val activeServer = bindings.serverSessionViewModel.activeServer.value
        val useRoom = supportsFullCatalogSyncForActiveServer(bindings, sourceRegistry)
        val (artists, knownTotal) = if (!useRoom) {
            vm.pluginLibraryState.value.sortedFollowedArtists to null
        } else if (activeServer != null) {
            val cached = vm.libraryArtists.value.sortedArtists
            val effective = if (cached.isNotEmpty()) cached else loadRoomArtists(libraryRepository, activeServer)
            val count = queryRoomArtistCount(libraryRepository, activeServer)
                ?: vm.libraryCounts.value.artistCount.takeIf { it > 0 }
            effective to count
        } else {
            vm.libraryArtists.value.sortedArtists to null
        }
        val items = artists.mapIndexed { idx, artist ->
            UiChildItem(
                id = artist.id,
                entryId = artist.id,
                title = artist.name,
                occurrence = 1,
                targetId = "library.artist.detail",
                params = mapOf("artistId" to artist.id, "index" to idx.toString()),
            )
        }
        return ChildrenSourceResult(
            loading = false,
            items = items,
            knownTotalCount = knownTotal,
            isPartial = knownTotal != null && knownTotal > items.size,
        )
    }

    private suspend fun buildSongChildren(bindings: AppShellAutomationBindings): ChildrenSourceResult {
        val vm = bindings.libraryBrowseViewModel
        val activeServer = bindings.serverSessionViewModel.activeServer.value
        val useRoom = supportsFullCatalogSyncForActiveServer(bindings, sourceRegistry)
        val (songs, knownTotal) = if (!useRoom) {
            val liked = vm.pluginLibraryState.value.likedSongs
            val total = vm.pluginLibraryState.value.likedPlaylist?.songCount?.takeIf { it > 0 }
            liked to total
        } else if (activeServer != null) {
            val cached = vm.allSongs.value
            val effective = if (cached.isNotEmpty()) {
                cached
            } else {
                loadRoomSongs(libraryRepository, activeServer, vm.selectedSongSortOrder.value)
            }
            val count = queryRoomSongCount(libraryRepository, activeServer)
                ?: vm.libraryCounts.value.songCount.takeIf { it > 0 }
            effective to count
        } else {
            vm.allSongs.value to null
        }
        val counts = HashMap<String, Int>()
        val items = songs.mapIndexed { idx, song ->
            val occ = (counts[song.id] ?: 0) + 1
            counts[song.id] = occ
            val entryId = "${idx}_${song.id}"
            UiChildItem(
                id = song.id,
                entryId = entryId,
                title = song.title,
                subtitle = song.displayArtist.takeIf { it.isNotBlank() },
                occurrence = occ,
                targetId = "library.songs",
                params = mapOf("trackId" to song.id, "entryId" to entryId, "occurrence" to occ.toString()),
            )
        }
        return ChildrenSourceResult(
            loading = false,
            items = items,
            knownTotalCount = knownTotal,
            isPartial = knownTotal != null && knownTotal > items.size,
        )
    }

    private fun buildQueueChildren(): ChildrenSourceResult {
        val queueSnapshot = playbackController.playbackState.value.queueSnapshot
        val queue = queueSnapshot.items
        val counts = HashMap<String, Int>()
        val items = queue.mapIndexed { idx, item ->
            val occ = (counts[item.song.id] ?: 0) + 1
            counts[item.song.id] = occ
            val isCurrent = idx == queueSnapshot.currentIndex
            UiChildItem(
                id = item.song.id,
                entryId = item.queueItemId,
                title = item.song.title,
                subtitle = item.song.displayArtist.takeIf { it.isNotBlank() },
                occurrence = occ,
                targetId = "player.queue.item",
                params = mapOf(
                    "trackId" to item.song.id,
                    "entryId" to item.queueItemId,
                    "occurrence" to occ.toString(),
                    "index" to idx.toString(),
                    "isCurrent" to isCurrent.toString(),
                ),
            )
        }
        return ChildrenSourceResult(loading = false, items = items)
    }

    private fun buildLicenseChildren(): ChildrenSourceResult {
        val entries = registry?.openSourceLicenseItems.orEmpty()
        val items = entries.mapIndexed { idx, entry ->
            UiChildItem(
                id = entry.id,
                entryId = entry.id,
                title = entry.name,
                subtitle = listOfNotNull(entry.version, entry.licenses.joinToString(", ").takeIf { it.isNotBlank() })
                    .joinToString(" · ")
                    .takeIf { it.isNotBlank() },
                occurrence = 1,
                targetId = "settings.licenses.item",
                params = mapOf("itemId" to entry.id, "entryId" to entry.id, "index" to idx.toString()),
            )
        }
        return ChildrenSourceResult(loading = false, items = items)
    }

    internal companion object {
        const val DEFAULT_PAGE_SIZE: Int = 50
        const val MAX_PAGE_SIZE: Int = 100
        const val MAX_ROOM_ALBUM_QUERY: Int = 5_000

        suspend fun loadRoomAlbums(
            repo: LibraryRepository?,
            server: ServerConfig,
        ): List<Album> {
            if (repo == null) return emptyList()
            return runSuspendCatching {
                if (server.isLocalFolder) {
                    repo.loadLocalAlbums(server.id, AlbumListType.ALPHABETICAL_BY_NAME, MAX_ROOM_ALBUM_QUERY)
                        .ifEmpty { repo.loadLocalAlbums(server.id, AlbumListType.NEWEST, MAX_ROOM_ALBUM_QUERY) }
                } else {
                    val alphabetical = repo.loadCachedHomeAlbums(
                        serverId = server.id,
                        type = AlbumListType.ALPHABETICAL_BY_NAME,
                        musicFolderId = server.musicFolderId,
                        limit = MAX_ROOM_ALBUM_QUERY,
                    )
                    val newest = repo.loadCachedHomeAlbums(
                        serverId = server.id,
                        type = AlbumListType.NEWEST,
                        musicFolderId = server.musicFolderId,
                        limit = MAX_ROOM_ALBUM_QUERY,
                    )
                    (alphabetical + newest).distinctBy { it.id }
                }
            }.getOrDefault(emptyList())
        }

        suspend fun loadRoomArtists(
            repo: LibraryRepository?,
            server: ServerConfig,
        ): List<Artist> {
            if (repo == null) return emptyList()
            return runSuspendCatching {
                repo.observeArtists(server.id).first().sortedBy { it.name.lowercase() }
            }.getOrDefault(emptyList())
        }

        suspend fun loadRoomSongs(
            repo: LibraryRepository?,
            server: ServerConfig,
            sortOrder: LibrarySongSortOrder = LibrarySongSortOrder.Default,
        ): List<Song> {
            if (repo == null) return emptyList()
            return runSuspendCatching {
                repo.observeAllSongs(server.id, sortOrder).first()
            }.getOrDefault(emptyList())
        }

        suspend fun loadRoomPlaylists(
            repo: LibraryRepository?,
            server: ServerConfig,
        ): List<Playlist> {
            if (repo == null) return emptyList()
            return runSuspendCatching {
                repo.observePlaylists(server.id).first()
            }.getOrDefault(emptyList())
        }

        suspend fun queryRoomAlbumCount(repo: LibraryRepository?, server: ServerConfig): Int? =
            repo?.let { runSuspendCatching { it.observeAlbumCount(server.id, server.musicFolderId).first() }.getOrNull() }
                ?.takeIf { it > 0 }

        suspend fun queryRoomArtistCount(repo: LibraryRepository?, server: ServerConfig): Int? =
            repo?.let { runSuspendCatching { it.observeArtistCount(server.id).first() }.getOrNull() }
                ?.takeIf { it > 0 }

        suspend fun queryRoomSongCount(repo: LibraryRepository?, server: ServerConfig): Int? =
            repo?.let { runSuspendCatching { it.observeSongCount(server.id).first() }.getOrNull() }
                ?.takeIf { it > 0 }
    }
}
