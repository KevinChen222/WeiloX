package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.PluginPodcastDetail
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.ui.AlbumCacheCompleteness
import com.amplayer.navidrome.ui.DetailRefreshEngine
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.DetailRouteStarOverlay
import com.amplayer.navidrome.ui.RouteDetailStateCache
import com.amplayer.navidrome.ui.RouteScopedDetailState
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.classifyAlbumCacheCompleteness
import com.amplayer.navidrome.ui.common.ErrorMessages
import com.amplayer.navidrome.ui.plugin.PluginArtistPaginationState
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.PluginTrackListPaginationState
import com.amplayer.navidrome.ui.plugin.resolveSyncedPluginPlaylistSongCount
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Coordinates route-scoped Album, Artist, Playlist, and Podcast detail caches, optimistic star
 * overlays, and bounded pagination/sort maps (`<= 48` entries via [RouteDetailStateCache]).
 */
internal class DetailRouteCoordinator(
    private val scope: CoroutineScope,
    private val activeServer: StateFlow<ServerConfig?>,
    private val libraryRepository: LibraryRepository,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val sourceRegistry: SourceRegistry?,
    private val isOfflineMode: () -> Boolean,
    private val getString: (Int, Array<out Any>) -> String,
    private val currentPluginLibraryState: () -> PluginLibraryState,
    private val updatePluginLibraryState: ((PluginLibraryState) -> PluginLibraryState) -> Unit,
    private val onPluginPlaylistSongCountSynced: (
        serverId: ServerId,
        playlistId: String,
        songCount: Int,
        isComplete: Boolean,
        expectedAuthRevision: Long?,
    ) -> Unit = { serverId, playlistId, songCount, isComplete, expectedAuthRevision ->
        updatePluginLibraryState { state ->
            state.withPlaylistSongCountSynced(
                targetServerId = serverId,
                playlistId = playlistId,
                resolvedSongCount = songCount,
                isComplete = isComplete,
                expectedAuthRevision = expectedAuthRevision,
            )
        }
    },
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    val albumDetailCache = RouteDetailStateCache<Album, AlbumWithSongs>(maxEntries = BROWSE_DETAIL_CACHE_LIMIT, clockMs = clockMs)
    val artistDetailCache = RouteDetailStateCache<Artist, ArtistWithAlbums>(maxEntries = BROWSE_DETAIL_CACHE_LIMIT, clockMs = clockMs)
    val playlistDetailCache = RouteDetailStateCache<Playlist, PlaylistWithSongs>(maxEntries = BROWSE_DETAIL_CACHE_LIMIT, clockMs = clockMs)
    val podcastDetailCache = RouteDetailStateCache<Podcast, PluginPodcastDetail>(maxEntries = BROWSE_DETAIL_CACHE_LIMIT, clockMs = clockMs)
    val albumStarOverlay = DetailRouteStarOverlay()
    val artistStarOverlay = DetailRouteStarOverlay()
    val savedCheckCache = PluginCollectionSavedCheckCache(clockMs = clockMs)

    private val artistExtrasCoordinator = ArtistExtrasCoordinator(
        scope = scope, libraryRepository = libraryRepository,
        sessionCoordinator = sessionCoordinator, sourceRegistry = sourceRegistry,
        isOfflineMode = isOfflineMode, cacheLimit = BROWSE_DETAIL_CACHE_LIMIT,
        onPluginArtistAvatarResolved = ::hydrateArtistAvatar, clockMs = clockMs,
    )
    private val pluginArtistSectionsCoordinator = PluginArtistSectionsCoordinator(
        scope = scope, sessionCoordinator = sessionCoordinator, sourceRegistry = sourceRegistry,
        isOfflineMode = isOfflineMode,
        currentAuthScope = { sid -> currentPluginLibraryState().takeIf { it.serverId == sid }?.let { it.authRevision to it.isLoggedIn } ?: (0L to false) },
        formatError = { error -> ErrorMessages.formatDetailLoadError(error, getString) },
        cacheLimit = BROWSE_DETAIL_CACHE_LIMIT, clockMs = clockMs,
    )

    private val detailRefreshEngine = DetailRefreshEngine(
        scope = scope,
        sessionCoordinator = sessionCoordinator,
        isOfflineMode = isOfflineMode,
        formatError = { error -> ErrorMessages.formatDetailLoadError(error, getString) },
        offlineErrorMessage = { getString(R.string.bm_detail_offline_cannot_load, emptyArray()) },
        cacheLimit = BROWSE_DETAIL_CACHE_LIMIT,
        clockMs = clockMs,
    )

    fun invalidateDetailFreshness(type: DetailRefreshEngine.DetailType, key: DetailRouteKey) {
        detailRefreshEngine.invalidate(type, key)
        when (type) {
            DetailRefreshEngine.DetailType.ALBUM -> albumDetailCache.invalidateFreshness(key)
            DetailRefreshEngine.DetailType.ARTIST -> artistDetailCache.invalidateFreshness(key)
            DetailRefreshEngine.DetailType.PLAYLIST -> playlistDetailCache.invalidateFreshness(key)
            DetailRefreshEngine.DetailType.PODCAST -> podcastDetailCache.invalidateFreshness(key)
        }
    }

    val commitLock: Any
        get() = detailRefreshEngine.commitLock

    private val artistPaginationStates =
        MutableStateFlow<Map<DetailRouteKey, PluginArtistPaginationState>>(emptyMap())
    private val playlistPaginationStates =
        MutableStateFlow<Map<DetailRouteKey, PluginTrackListPaginationState>>(emptyMap())
    private val albumPaginationStates =
        MutableStateFlow<Map<DetailRouteKey, PluginTrackListPaginationState>>(emptyMap())
    private val podcastPaginationStates =
        MutableStateFlow<Map<DetailRouteKey, PluginTrackListPaginationState>>(emptyMap())
    private val podcastSortOrders =
        MutableStateFlow<Map<DetailRouteKey, PodcastEpisodeSortOrder>>(emptyMap())

    private val artistAlbumsLoadMoreJobs = mutableMapOf<DetailRouteKey, Job>()
    private val artistSongsLoadMoreJobs = mutableMapOf<DetailRouteKey, Job>()
    private val playlistSongsLoadMoreJobs = mutableMapOf<DetailRouteKey, Job>()
    private val albumSongsLoadMoreJobs = mutableMapOf<DetailRouteKey, Job>()
    private val podcastEpisodesLoadMoreJobs = mutableMapOf<DetailRouteKey, Job>()

    internal val podcastSortOrderMapSizeForTest: Int
        get() = podcastSortOrders.value.size

    internal val podcastPaginationMapSizeForTest: Int
        get() = podcastPaginationStates.value.size

    fun albumPaginationSnapshot(key: DetailRouteKey): PluginTrackListPaginationState? =
        albumPaginationStates.value[key]

    fun playlistPaginationSnapshot(key: DetailRouteKey): PluginTrackListPaginationState? =
        playlistPaginationStates.value[key]

    fun podcastPaginationSnapshot(key: DetailRouteKey): PluginTrackListPaginationState? =
        podcastPaginationStates.value[key]

    fun podcastSortOrderSnapshot(key: DetailRouteKey): PodcastEpisodeSortOrder =
        podcastSortOrders.value[key] ?: PodcastEpisodeSortOrder.NEWEST_FIRST

    fun cancelPlaylistSongsLoadMore(key: DetailRouteKey) {
        playlistSongsLoadMoreJobs.remove(key)?.cancel()
    }

    fun cancelAlbumSongsLoadMore(key: DetailRouteKey) {
        albumSongsLoadMoreJobs.remove(key)?.cancel()
    }

    private fun usesRoomDetailMirror(serverId: ServerId): Boolean =
        serverId.usesRoomCatalogMirror(sourceRegistry, currentPluginLibraryState().takeIf { it.serverId == serverId }?.capabilities)

    fun observeAlbumRouteState(serverId: ServerId, albumId: String): StateFlow<RouteScopedDetailState<Album, AlbumWithSongs>> {
        val key = DetailRouteKey(serverId = serverId, entityId = albumId)
        return albumDetailCache.observe(
            key = key,
            scope = scope,
            upstreamDetail = {
                if (!usesRoomDetailMirror(serverId)) flowOf(null) else libraryRepository.observeAlbumDetail(serverId, albumId)
            },
            extractSummary = { it.album },
            commitUpstreamDetail = { observed ->
                synchronized(detailRefreshEngine.commitLock) {
                    val effectiveStarred = albumStarOverlay.resolveForUpstream(key, observed.album.isStarred)
                    val reconciled = if (effectiveStarred == observed.album.isStarred) {
                        observed
                    } else {
                        observed.copy(album = observed.album.copy(isStarred = effectiveStarred))
                    }
                    if (reconciled.songs.isNotEmpty()) {
                        albumDetailCache.clearError(key)
                    }
                    albumDetailCache.putDetailWithFreshness(key, reconciled, AlbumWithSongs::album, recordFresh = false)
                }
            },
        )
    }

    fun observeArtistRouteState(
        serverId: ServerId,
        artistId: String,
    ): StateFlow<RouteScopedDetailState<Artist, ArtistWithAlbums>> {
        val key = DetailRouteKey(serverId = serverId, entityId = artistId)
        return artistDetailCache.observe(
            key = key,
            scope = scope,
            upstreamDetail = {
                if (!usesRoomDetailMirror(serverId)) flowOf(null) else libraryRepository.observeArtistDetail(serverId, artistId)
            },
            extractSummary = { it.artist },
            commitUpstreamDetail = { observed ->
                synchronized(detailRefreshEngine.commitLock) {
                    val effectiveStarred = artistStarOverlay.resolveForUpstream(key, observed.artist.isStarred)
                    val reconciled = if (effectiveStarred == observed.artist.isStarred) {
                        observed
                    } else {
                        observed.copy(artist = observed.artist.copy(isStarred = effectiveStarred))
                    }
                    if (reconciled.albums.isNotEmpty()) {
                        artistDetailCache.clearError(key)
                    }
                    artistDetailCache.putDetailWithFreshness(key, reconciled, ArtistWithAlbums::artist, recordFresh = false)
                }
            },
        )
    }

    fun observePluginArtistPaginationState(
        serverId: ServerId,
        artistId: String,
    ): StateFlow<PluginArtistPaginationState> {
        val key = DetailRouteKey(serverId = serverId, entityId = artistId)
        return artistPaginationStates.mapBrowseState { it[key] ?: PluginArtistPaginationState() }
    }

    fun observeArtistExtras(serverId: ServerId, artistId: String): StateFlow<ArtistExtrasState> =
        artistExtrasCoordinator.observeArtistExtras(serverId, artistId)

    fun observeArtistAppearsOnAlbums(serverId: ServerId, artistId: String): Flow<ImmutableList<Album>> =
        artistExtrasCoordinator.observeAppearsOnAlbums(serverId, artistId)

    fun ensureArtistExtrasLoaded(
        serverId: ServerId, artistId: String, artistName: String?, artistSeed: Artist? = null, force: Boolean = false,
    ) = artistExtrasCoordinator.ensureLoaded(serverId, artistId, artistName, artistSeed, force)

    fun observePluginArtistSections(serverId: ServerId, artistId: String): StateFlow<PluginArtistSectionsLoadState> =
        pluginArtistSectionsCoordinator.observeArtistSections(serverId, artistId)

    fun ensurePluginArtistSectionsLoaded(serverId: ServerId, artist: Artist, force: Boolean = false) =
        pluginArtistSectionsCoordinator.ensureLoaded(serverId, artist, force)

    fun loadMorePluginArtistSection(serverId: ServerId, artist: Artist, sectionId: String) =
        pluginArtistSectionsCoordinator.loadMoreSection(serverId, artist, sectionId)

    fun retryPluginArtistSection(serverId: ServerId, artist: Artist, sectionId: String) =
        pluginArtistSectionsCoordinator.retrySection(serverId, artist, sectionId)

    fun onPluginAuthStateChanged(serverId: ServerId) {
        detailRefreshEngine.invalidateByServer(serverId)
        pluginArtistSectionsCoordinator.onAuthStateChanged(serverId)
        artistExtrasCoordinator.onAuthStateChanged(serverId)
        savedCheckCache.invalidateByServer(serverId)
        listOf(artistAlbumsLoadMoreJobs, artistSongsLoadMoreJobs, playlistSongsLoadMoreJobs, albumSongsLoadMoreJobs, podcastEpisodesLoadMoreJobs)
            .forEach { jobs -> jobs.keys.filter { it.serverId == serverId }.forEach { jobs.remove(it)?.cancel() } }
        albumDetailCache.invalidateByServer(serverId); artistDetailCache.invalidateByServer(serverId)
        playlistDetailCache.invalidateByServer(serverId); podcastDetailCache.invalidateByServer(serverId)
        artistPaginationStates.update { it.filterKeys { k -> k.serverId != serverId } }
        playlistPaginationStates.update { it.filterKeys { k -> k.serverId != serverId } }
        albumPaginationStates.update { it.filterKeys { k -> k.serverId != serverId } }
        podcastPaginationStates.update { it.filterKeys { k -> k.serverId != serverId } }
        podcastSortOrders.update { it.filterKeys { k -> k.serverId != serverId } }
    }

    fun evictDeletedPlaylist(key: DetailRouteKey) {
        playlistSongsLoadMoreJobs.remove(key)?.cancel()
        detailRefreshEngine.invalidate(DetailRefreshEngine.DetailType.PLAYLIST, key)
        playlistDetailCache.invalidateKey(key)
        playlistPaginationStates.update { if (key in it) it - key else it }
    }

    fun loadMorePluginArtistAlbums(serverId: ServerId, artistId: String) {
        if (!serverId.isPluginId) return
        val registry = sourceRegistry ?: return
        val key = DetailRouteKey(serverId = serverId, entityId = artistId)
        val current = artistPaginationStates.value[key] ?: return
        if (current.isLoadingMoreAlbums || !current.hasMoreAlbums) return
        val nextPage = current.nextAlbumsPageToLoad ?: return
        val epoch = sessionCoordinator.currentEpoch()
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        val artistSeed = artistDetailCache.snapshot(key, ArtistWithAlbums::artist).summary
            ?: Artist(id = artistId, serverId = serverId, name = artistId)

        artistAlbumsLoadMoreJobs[key]?.cancel()
        updateArtistPaginationState(key) {
            it.copy(isLoadingMoreAlbums = true, albumsLoadMoreError = null)
        }
        artistAlbumsLoadMoreJobs[key] = scope.launch {
            val result = runSuspendCatching {
                registry.getArtistAlbums(serverId = serverId, artist = artistSeed, page = nextPage).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            result.onSuccess { pageResult ->
                val existingDetail = artistDetailCache.snapshot(key, ArtistWithAlbums::artist).detail
                val existingAlbums = existingDetail?.albums.orEmpty()
                val latestPagination = artistPaginationStates.value[key] ?: current
                val (mergedAlbums, nextPagination) = latestPagination.mergeAlbumsPageResult(
                    existingAlbums = existingAlbums,
                    pageResult = pageResult,
                )
                val nextDetail = existingDetail?.copy(albums = mergedAlbums)
                    ?: ArtistWithAlbums(artist = artistSeed, albums = mergedAlbums)
                artistDetailCache.putDetail(
                    key = key,
                    detail = nextDetail,
                    extractSummary = ArtistWithAlbums::artist,
                )
                updateArtistPaginationState(key) { nextPagination }
            }.onFailure { err ->
                updateArtistPaginationState(key) {
                    it.copy(
                        isLoadingMoreAlbums = false,
                        albumsLoadMoreError = ErrorMessages.formatDetailLoadError(err, getString),
                    )
                }
            }
        }
    }

    fun loadMorePluginArtistSongs(serverId: ServerId, artistId: String) {
        if (!serverId.isPluginId) return
        val registry = sourceRegistry ?: return
        val key = DetailRouteKey(serverId = serverId, entityId = artistId)
        val current = artistPaginationStates.value[key] ?: return
        if (current.isLoadingMoreSongs || !current.hasMoreSongs) return
        val nextPage = current.nextSongsPageToLoad ?: return
        val epoch = sessionCoordinator.currentEpoch()
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        val artistSeed = artistDetailCache.snapshot(key, ArtistWithAlbums::artist).summary
            ?: Artist(id = artistId, serverId = serverId, name = artistId)

        artistSongsLoadMoreJobs[key]?.cancel()
        updateArtistPaginationState(key) {
            it.copy(isLoadingMoreSongs = true, songsLoadMoreError = null)
        }
        artistSongsLoadMoreJobs[key] = scope.launch {
            val result = runSuspendCatching {
                registry.getArtistSongs(serverId = serverId, artist = artistSeed, page = nextPage).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            result.onSuccess { pageResult ->
                updateArtistPaginationState(key) { state ->
                    state.mergeSongsPageResult(pageResult)
                }
            }.onFailure { err ->
                updateArtistPaginationState(key) {
                    it.copy(
                        isLoadingMoreSongs = false,
                        songsLoadMoreError = ErrorMessages.formatDetailLoadError(err, getString),
                    )
                }
            }
        }
    }

    private fun updateArtistPaginationState(
        key: DetailRouteKey,
        transform: (PluginArtistPaginationState) -> PluginArtistPaginationState,
    ) {
        artistPaginationStates.update { map ->
            val current = map[key] ?: PluginArtistPaginationState()
            RouteDetailStateCache.putBounded(map, key, transform(current), BROWSE_DETAIL_CACHE_LIMIT)
        }
    }

    fun observePluginPlaylistPaginationState(
        serverId: ServerId,
        playlistId: String,
    ): StateFlow<PluginTrackListPaginationState> {
        val key = DetailRouteKey(serverId = serverId, entityId = playlistId)
        return playlistPaginationStates.mapBrowseState { it[key] ?: PluginTrackListPaginationState() }
    }

    fun loadMorePluginPlaylistSongs(serverId: ServerId, playlistId: String) {
        if (!serverId.isPluginId) return
        val registry = sourceRegistry ?: return
        val key = DetailRouteKey(serverId = serverId, entityId = playlistId)
        val current = playlistPaginationStates.value[key] ?: return
        if (current.isLoadingMoreSongs || !current.hasMoreSongs) return
        val nextPage = current.nextSongsPageToLoad ?: return
        val epoch = sessionCoordinator.currentEpoch()
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        val expectedAuthRevision = currentPluginLibraryState()
            .takeIf { it.serverId == serverId }
            ?.authRevision
        val snapshot = playlistDetailCache.snapshot(key, PlaylistWithSongs::playlist)
        val playlistSeed = snapshot.detail?.playlist
            ?: snapshot.summary
            ?: Playlist(id = playlistId, serverId = serverId, name = playlistId)

        playlistSongsLoadMoreJobs[key]?.cancel()
        updatePlaylistPaginationState(key) {
            it.copy(isLoadingMoreSongs = true, songsLoadMoreError = null)
        }
        playlistSongsLoadMoreJobs[key] = scope.launch {
            val result = runSuspendCatching {
                registry.getPlaylistSongs(serverId = serverId, playlist = playlistSeed, page = nextPage).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            result.onSuccess { pageResult ->
                val existingDetail = playlistDetailCache.snapshot(key, PlaylistWithSongs::playlist).detail
                val existingSongs = existingDetail?.songs.orEmpty()
                val latestPagination = playlistPaginationStates.value[key] ?: current
                val (mergedSongs, nextPagination) = latestPagination.mergeSongsPageResult(
                    existingSongs = existingSongs,
                    pageResult = pageResult,
                )
                val basePlaylist = existingDetail?.playlist ?: playlistSeed
                val libraryKnownCount = currentPluginLibraryState()
                    .knownPlaylistSongCount(serverId, playlistId) ?: 0
                val updatedSongCount = resolveSyncedPluginPlaylistSongCount(
                    existingCount = maxOf(basePlaylist.songCount, libraryKnownCount),
                    reportedCount = basePlaylist.songCount,
                    loadedCount = mergedSongs.size,
                    isPaginationComplete = nextPagination.songsIsEnd,
                )
                playlistDetailCache.putDetail(
                    key = key,
                    detail = PlaylistWithSongs(
                        playlist = basePlaylist.copy(songCount = updatedSongCount),
                        songs = mergedSongs,
                    ),
                    extractSummary = PlaylistWithSongs::playlist,
                )
                updatePlaylistPaginationState(key) { nextPagination }
                onPluginPlaylistSongCountSynced(
                    serverId,
                    playlistId,
                    updatedSongCount,
                    nextPagination.songsIsEnd,
                    expectedAuthRevision,
                )
            }.onFailure { err ->
                updatePlaylistPaginationState(key) {
                    it.copy(
                        isLoadingMoreSongs = false,
                        songsLoadMoreError = ErrorMessages.formatDetailLoadError(err, getString),
                    )
                }
            }
        }
    }

    fun updatePlaylistPaginationState(
        key: DetailRouteKey,
        transform: (PluginTrackListPaginationState) -> PluginTrackListPaginationState,
    ) {
        playlistPaginationStates.update { map ->
            val current = map[key] ?: PluginTrackListPaginationState()
            RouteDetailStateCache.putBounded(map, key, transform(current), BROWSE_DETAIL_CACHE_LIMIT)
        }
    }

    fun observePluginAlbumPaginationState(
        serverId: ServerId,
        albumId: String,
    ): StateFlow<PluginTrackListPaginationState> {
        val key = DetailRouteKey(serverId = serverId, entityId = albumId)
        return albumPaginationStates.mapBrowseState { it[key] ?: PluginTrackListPaginationState() }
    }

    fun loadMorePluginAlbumSongs(serverId: ServerId, albumId: String) {
        if (!serverId.isPluginId) return
        val registry = sourceRegistry ?: return
        val key = DetailRouteKey(serverId = serverId, entityId = albumId)
        val current = albumPaginationStates.value[key] ?: return
        if (current.isLoadingMoreSongs || !current.hasMoreSongs) return
        val nextPage = current.nextSongsPageToLoad ?: return
        val epoch = sessionCoordinator.currentEpoch()
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        val snapshot = albumDetailCache.snapshot(key, AlbumWithSongs::album)
        val albumSeed = snapshot.detail?.album
            ?: snapshot.summary
            ?: Album(id = albumId, serverId = serverId, title = albumId, displayArtist = "")

        albumSongsLoadMoreJobs[key]?.cancel()
        updateAlbumPaginationState(key) {
            it.copy(isLoadingMoreSongs = true, songsLoadMoreError = null)
        }
        albumSongsLoadMoreJobs[key] = scope.launch {
            val result = runSuspendCatching { registry.getAlbumSongs(serverId, albumSeed, nextPage).getOrThrow() }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            result.onSuccess { pageResult ->
                val latestSnapshot = albumDetailCache.snapshot(key, AlbumWithSongs::album)
                val existingDetail = latestSnapshot.detail
                val latestPagination = albumPaginationStates.value[key] ?: current
                val (mergedSongs, nextPagination) = latestPagination.mergeSongsPageResult(existingDetail?.songs.orEmpty(), pageResult)
                val baseAlbum = when {
                    existingDetail?.album != null && latestSnapshot.summary != null ->
                        mergeAlbumMetadata(existingDetail.album, latestSnapshot.summary)
                    existingDetail?.album != null -> existingDetail.album
                    latestSnapshot.summary != null -> mergeAlbumMetadata(latestSnapshot.summary, albumSeed)
                    else -> albumSeed
                }
                val updatedSongCount = if (nextPagination.songsIsEnd) mergedSongs.size else maxOf(baseAlbum.songCount, mergedSongs.size)
                albumDetailCache.putDetail(key, AlbumWithSongs(baseAlbum.copy(songCount = updatedSongCount), mergedSongs), AlbumWithSongs::album)
                updateAlbumPaginationState(key) { nextPagination }
            }.onFailure { err ->
                updateAlbumPaginationState(key) {
                    it.copy(isLoadingMoreSongs = false, songsLoadMoreError = ErrorMessages.formatDetailLoadError(err, getString))
                }
            }
        }
    }

    fun updateAlbumPaginationState(
        key: DetailRouteKey,
        transform: (PluginTrackListPaginationState) -> PluginTrackListPaginationState,
    ) {
        albumPaginationStates.update { map ->
            val current = map[key] ?: PluginTrackListPaginationState()
            RouteDetailStateCache.putBounded(map, key, transform(current), BROWSE_DETAIL_CACHE_LIMIT)
        }
    }

    fun observePlaylistRouteState(
        serverId: ServerId,
        playlistId: String,
    ): StateFlow<RouteScopedDetailState<Playlist, PlaylistWithSongs>> {
        val key = DetailRouteKey(serverId = serverId, entityId = playlistId)
        return playlistDetailCache.observe(
            key = key,
            scope = scope,
            upstreamDetail = {
                if (isRemotePluginPlaylist(serverId, playlistId)) {
                    flowOf(null)
                } else {
                    libraryRepository.observePlaylistDetail(serverId, playlistId)
                }
            },
            extractSummary = { it.playlist },
            commitUpstreamDetail = { observed ->
                if (observed.songs.isNotEmpty()) {
                    playlistDetailCache.clearError(key)
                }
                playlistDetailCache.putDetailWithFreshness(key, observed, PlaylistWithSongs::playlist, recordFresh = false)
            },
        )
    }

    fun openAlbum(album: Album) {
        val key = DetailRouteKey(serverId = album.serverId, entityId = album.id)
        seedAlbumCache(key = key, incoming = album)
        launchAlbumRefresh(key = key)
    }

    fun prepareAlbumById(serverId: ServerId, albumId: String, fallbackSummary: Album? = null) {
        val key = DetailRouteKey(serverId = serverId, entityId = albumId)
        if (fallbackSummary != null) seedAlbumCache(key = key, incoming = fallbackSummary)
        launchAlbumRefresh(key = key)
    }

    fun ensureAlbumPrepared(serverId: ServerId, albumId: String, fallbackSummary: Album? = null) {
        val key = DetailRouteKey(serverId = serverId, entityId = albumId)
        if (fallbackSummary != null) seedAlbumCache(key = key, incoming = fallbackSummary)
        launchAlbumRefresh(key)
    }

    private fun seedAlbumCache(key: DetailRouteKey, incoming: Album) {
        synchronized(detailRefreshEngine.commitLock) {
            albumDetailCache.seedOrMergeSummary(key = key, summary = incoming) { existing, next ->
                val merged = mergeAlbumMetadata(primary = existing, fallback = next)
                if (next.isStarred && !merged.isStarred) {
                    merged.copy(isStarred = true, starredAtEpochMs = merged.starredAtEpochMs ?: next.starredAtEpochMs)
                } else {
                    merged
                }
            }
            albumDetailCache.updateDetailIfPresent(key) { existingDetail ->
                val upgraded = mergeAlbumMetadata(primary = existingDetail.album, fallback = incoming)
                if (upgraded == existingDetail.album) existingDetail else existingDetail.copy(album = upgraded)
            }
        }
    }

    private fun mergeAlbumMetadata(primary: Album, fallback: Album): Album {
        val resolvedTitle = if (primary.title.isNotBlank() && primary.title != primary.id) primary.title else fallback.title.ifBlank { primary.title }
        return primary.copy(
            title = resolvedTitle,
            sortName = primary.sortName?.takeIf { it.isNotBlank() } ?: fallback.sortName,
            displayArtist = primary.displayArtist.ifBlank { fallback.displayArtist },
            artistId = primary.artistId?.takeIf { it.isNotBlank() } ?: fallback.artistId,
            artists = primary.artists.ifEmpty { fallback.artists },
            albumArtists = primary.albumArtists.ifEmpty { fallback.albumArtists },
            coverArtId = primary.coverArtId?.takeIf { it.isNotBlank() } ?: fallback.coverArtId,
            year = primary.year ?: fallback.year,
            genres = primary.genres.ifEmpty { fallback.genres },
            songCount = if (primary.songCount > 0) primary.songCount else fallback.songCount,
            durationSec = if (primary.durationSec > 0) primary.durationSec else fallback.durationSec,
            playCount = if (primary.playCount > 0L) primary.playCount else fallback.playCount,
            starredAtEpochMs = primary.starredAtEpochMs ?: if (primary.isStarred) fallback.starredAtEpochMs else null,
            createdAtEpochMs = primary.createdAtEpochMs ?: fallback.createdAtEpochMs,
            isCompilation = primary.isCompilation || fallback.isCompilation,
            discTitles = primary.discTitles.ifEmpty { fallback.discTitles },
            musicFolderId = primary.musicFolderId ?: fallback.musicFolderId,
            copyright = primary.copyright?.takeIf { it.isNotBlank() } ?: fallback.copyright,
            recordLabel = primary.recordLabel?.takeIf { it.isNotBlank() } ?: fallback.recordLabel,
            catalogNumber = primary.catalogNumber?.takeIf { it.isNotBlank() } ?: fallback.catalogNumber,
            releaseVersion = primary.releaseVersion?.takeIf { it.isNotBlank() } ?: fallback.releaseVersion,
            originalReleaseDate = primary.originalReleaseDate?.takeIf { it.isNotBlank() } ?: fallback.originalReleaseDate,
            musicBrainzId = primary.musicBrainzId?.takeIf { it.isNotBlank() } ?: fallback.musicBrainzId,
            sourcePayloadJson = primary.sourcePayloadJson?.takeIf { it.isNotBlank() } ?: fallback.sourcePayloadJson,
            releaseTypes = primary.releaseTypes.ifEmpty { fallback.releaseTypes },
            description = primary.description?.takeIf { it.isNotBlank() } ?: fallback.description,
            isExplicit = primary.isExplicit ?: fallback.isExplicit,
        )
    }

    fun refreshAlbumRoute(serverId: ServerId, albumId: String) {
        if (serverId.isPluginId) {
            savedCheckCache.invalidate(serverId, PluginCollectionType.ALBUM, albumId)
        }
        launchAlbumRefresh(DetailRouteKey(serverId, albumId), force = true)
    }

    private fun ensureArtistAuxiliaryData(serverId: ServerId, artist: Artist, force: Boolean = false) {
        artistExtrasCoordinator.ensureLoaded(serverId, artist.id, artist.name, artist, force)
        if (serverId.isPluginId) pluginArtistSectionsCoordinator.ensureLoaded(serverId, artist, force)
    }

    fun openArtist(artist: Artist) {
        val key = DetailRouteKey(serverId = artist.serverId, entityId = artist.id)
        val mergedArtist = seedArtistCache(key = key, incoming = artist)
        launchArtistRefresh(key = key)
        ensureArtistAuxiliaryData(artist.serverId, mergedArtist)
    }

    fun prepareArtistByRef(serverId: ServerId, artistRef: ArtistRef) {
        val key = DetailRouteKey(serverId = serverId, entityId = artistRef.id)
        val baseSeed = Artist(id = artistRef.id, serverId = serverId, name = artistRef.name)
        val enrichedSeed = resolveKnownFollowedArtist(serverId, artistRef.id)
            ?.let { mergeArtistSummary(existing = baseSeed, incoming = it) } ?: baseSeed
        val mergedArtist = seedArtistCache(key = key, incoming = enrichedSeed)
        launchArtistRefresh(key = key)
        ensureArtistAuxiliaryData(serverId, mergedArtist)
    }

    fun ensureArtistPrepared(serverId: ServerId, artistRef: ArtistRef) {
        val key = DetailRouteKey(serverId = serverId, entityId = artistRef.id)
        val baseSeed = Artist(id = artistRef.id, serverId = serverId, name = artistRef.name)
        val enrichedSeed = resolveKnownFollowedArtist(serverId, artistRef.id)
            ?.let { mergeArtistSummary(existing = baseSeed, incoming = it) } ?: baseSeed
        val resolvedArtist = seedArtistCache(key = key, incoming = enrichedSeed)
        ensureArtistAuxiliaryData(serverId, resolvedArtist)
        launchArtistRefresh(key)
    }

    private fun Artist.preferredArtwork(): String? =
        coverArtId?.takeUnless(String::isBlank) ?: artistImageUrl?.takeUnless(String::isBlank)

    private fun Artist.withHydratedArtworkIfMissing(avatarUrl: String): Artist {
        if (preferredArtwork() != null) return this
        return copy(coverArtId = avatarUrl, artistImageUrl = avatarUrl)
    }

    private fun mergeArtistSummary(existing: Artist, incoming: Artist): Artist {
        val incomingArtwork = incoming.preferredArtwork()
        val resolvedCoverArtId = existing.coverArtId?.takeUnless(String::isBlank)
            ?: existing.artistImageUrl?.takeUnless(String::isBlank)
            ?: incomingArtwork
        val resolvedArtistImageUrl = existing.artistImageUrl?.takeUnless(String::isBlank)
            ?: existing.coverArtId?.takeUnless(String::isBlank)
            ?: incomingArtwork
        val resolvedName = if (
            existing.name == existing.id &&
            incoming.name.isNotBlank() &&
            incoming.name != existing.id
        ) {
            incoming.name
        } else {
            existing.name
        }
        val resolvedAlbumCount = if (existing.albumCount > 0) existing.albumCount else incoming.albumCount
        val resolvedPayload = existing.sourcePayloadJson?.takeUnless(String::isBlank)
            ?: incoming.sourcePayloadJson?.takeUnless(String::isBlank)
        return existing.copy(
            name = resolvedName,
            albumCount = resolvedAlbumCount,
            coverArtId = resolvedCoverArtId,
            artistImageUrl = resolvedArtistImageUrl,
            sourcePayloadJson = resolvedPayload,
        )
    }

    private fun resolveKnownFollowedArtist(serverId: ServerId, artistId: String): Artist? {
        if (!serverId.isPluginId) return null
        return currentPluginLibraryState()
            .takeIf { it.serverId == serverId }
            ?.followedArtists
            ?.firstOrNull { it.id == artistId }
    }

    private fun seedArtistCache(key: DetailRouteKey, incoming: Artist): Artist =
        synchronized(detailRefreshEngine.commitLock) {
            artistDetailCache.seedOrMergeSummary(
                key = key,
                summary = incoming,
                merge = ::mergeArtistSummary,
            )
            artistDetailCache.updateDetailIfPresent(key) { existingDetail ->
                val upgraded = mergeArtistSummary(existing = existingDetail.artist, incoming = incoming)
                if (upgraded == existingDetail.artist) existingDetail else existingDetail.copy(artist = upgraded)
            }
            artistDetailCache.snapshot(key, ArtistWithAlbums::artist).let { it.detail?.artist ?: it.summary }
                ?: incoming
        }

    private fun hydrateArtistAvatar(serverId: ServerId, artistId: String, avatarUrl: String) {
        val normalized = avatarUrl.trim().takeIf { it.isNotEmpty() } ?: return
        val key = DetailRouteKey(serverId = serverId, entityId = artistId)
        synchronized(detailRefreshEngine.commitLock) {
            artistDetailCache.updateSummaryIfPresent(key) { existing ->
                existing.withHydratedArtworkIfMissing(normalized)
            }
            artistDetailCache.updateDetailIfPresent(key) { existingDetail ->
                val upgraded = existingDetail.artist.withHydratedArtworkIfMissing(normalized)
                if (upgraded == existingDetail.artist) existingDetail else existingDetail.copy(artist = upgraded)
            }
        }
    }

    fun refreshArtistRoute(serverId: ServerId, artistId: String) {
        val key = DetailRouteKey(serverId, artistId)
        if (serverId.isPluginId) {
            savedCheckCache.invalidate(serverId, PluginCollectionType.ARTIST, artistId)
        }
        launchArtistRefresh(key, force = true)
        val existing = artistDetailCache.snapshot(key, ArtistWithAlbums::artist)
        val resolvedArtist = existing.detail?.artist ?: existing.summary
            ?: Artist(id = artistId, serverId = serverId, name = artistId)
        ensureArtistAuxiliaryData(serverId, resolvedArtist, force = true)
    }

    fun openPlaylist(playlist: Playlist) {
        val key = DetailRouteKey(serverId = playlist.serverId, entityId = playlist.id)
        playlistDetailCache.seedSummary(key = key, summary = playlist, overwrite = false)
        launchPlaylistRefresh(key = key)
    }

    fun ensurePlaylistPrepared(serverId: ServerId, playlistId: String) =
        launchPlaylistRefresh(DetailRouteKey(serverId = serverId, entityId = playlistId))

    fun refreshPlaylistRoute(serverId: ServerId, playlistId: String) {
        if (isRemotePluginPlaylist(serverId, playlistId)) savedCheckCache.invalidate(serverId, PluginCollectionType.PLAYLIST, playlistId)
        launchPlaylistRefresh(DetailRouteKey(serverId, playlistId), force = true)
    }

    fun observePodcastRouteState(serverId: ServerId, podcastId: String): StateFlow<RouteScopedDetailState<Podcast, PluginPodcastDetail>> {
        val key = DetailRouteKey(serverId = serverId, entityId = podcastId)
        return podcastDetailCache.observe(key, scope, { flowOf(null) }, { it.podcast }, commitUpstreamDetail = {})
    }

    fun observePluginPodcastPaginationState(serverId: ServerId, podcastId: String): StateFlow<PluginTrackListPaginationState> =
        podcastPaginationStates.mapBrowseState { it[DetailRouteKey(serverId, podcastId)] ?: PluginTrackListPaginationState() }

    fun observePodcastSortOrder(serverId: ServerId, podcastId: String): StateFlow<PodcastEpisodeSortOrder> =
        podcastSortOrders.mapBrowseState { it[DetailRouteKey(serverId, podcastId)] ?: PodcastEpisodeSortOrder.NEWEST_FIRST }

    fun openPodcast(podcast: Podcast) {
        val resolvedServer = podcast.serverId ?: activeServer.value?.id ?: return
        val normalized = if (podcast.serverId == null) podcast.copy(serverId = resolvedServer) else podcast
        val key = DetailRouteKey(serverId = resolvedServer, entityId = normalized.id)
        podcastDetailCache.seedSummary(key = key, summary = normalized, overwrite = false)
        launchPodcastRefresh(key = key)
    }

    fun preparePodcastById(serverId: ServerId, podcastId: String, fallbackPodcast: Podcast? = null) {
        val key = DetailRouteKey(serverId = serverId, entityId = podcastId)
        if (fallbackPodcast != null) {
            val normalized = if (fallbackPodcast.serverId == null) fallbackPodcast.copy(serverId = serverId) else fallbackPodcast
            podcastDetailCache.seedSummary(key = key, summary = normalized, overwrite = false)
        }
        launchPodcastRefresh(key = key)
    }

    fun ensurePodcastPrepared(serverId: ServerId, podcastId: String, fallbackPodcast: Podcast? = null) {
        val key = DetailRouteKey(serverId = serverId, entityId = podcastId)
        if (fallbackPodcast != null) {
            val normalized = if (fallbackPodcast.serverId == null) fallbackPodcast.copy(serverId = serverId) else fallbackPodcast
            podcastDetailCache.seedSummary(key = key, summary = normalized, overwrite = false)
        }
        launchPodcastRefresh(key = key)
    }

    fun refreshPodcastRoute(serverId: ServerId, podcastId: String) {
        if (serverId.isPluginId) {
            savedCheckCache.invalidate(serverId, PluginCollectionType.PODCAST, podcastId)
        }
        launchPodcastRefresh(DetailRouteKey(serverId, podcastId), force = true)
    }

    fun setPodcastSortOrder(
        serverId: ServerId,
        podcastId: String,
        sortOrder: PodcastEpisodeSortOrder,
    ) {
        val key = DetailRouteKey(serverId = serverId, entityId = podcastId)
        if (podcastSortOrders.value[key] == sortOrder) return
        podcastSortOrders.update { map ->
            RouteDetailStateCache.putBounded(map, key, sortOrder, BROWSE_DETAIL_CACHE_LIMIT)
        }
        podcastEpisodesLoadMoreJobs.remove(key)?.cancel()
        launchPodcastRefresh(key = key, force = true)
    }

    fun loadMorePluginPodcastEpisodes(serverId: ServerId, podcastId: String) {
        if (!serverId.isPluginId) return
        val registry = sourceRegistry ?: return
        val key = DetailRouteKey(serverId = serverId, entityId = podcastId)
        val currentState = podcastPaginationStates.value[key] ?: return
        val nextPage = currentState.nextSongsPageToLoad ?: return
        if (currentState.isLoadingMoreSongs || podcastEpisodesLoadMoreJobs[key]?.isActive == true) return
        val seed = podcastDetailCache.snapshot(key, PluginPodcastDetail::podcast).let { snap ->
            snap.detail?.podcast ?: snap.summary
        } ?: Podcast(id = podcastId, title = podcastId, serverId = serverId)
        val sortOrder = podcastSortOrders.value[key] ?: PodcastEpisodeSortOrder.NEWEST_FIRST
        val epoch = sessionCoordinator.currentEpoch()

        updatePodcastPaginationState(key) { it.copy(isLoadingMoreSongs = true, songsLoadMoreError = null) }
        podcastEpisodesLoadMoreJobs[key] = scope.launch {
            val result = runSuspendCatching {
                registry.getPodcastEpisodes(
                    serverId = serverId,
                    podcast = seed,
                    page = nextPage,
                    sortOrder = sortOrder,
                ).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            result.onSuccess { pageResult ->
                val latestPagination = podcastPaginationStates.value[key] ?: currentState
                val currentDetail = podcastDetailCache.snapshot(key, PluginPodcastDetail::podcast).detail
                val existingEpisodes = currentDetail?.episodes.orEmpty()
                val (merged, updatedPagination) = latestPagination.mergeSongsPageResult(existingEpisodes, pageResult)
                updatePodcastPaginationState(key) { updatedPagination }
                if (currentDetail != null) {
                    podcastDetailCache.putDetail(
                        key = key,
                        detail = currentDetail.copy(
                            episodes = merged,
                            isEnd = updatedPagination.songsIsEnd,
                            page = updatedPagination.songsPage,
                            nextPage = updatedPagination.songsNextPage,
                        ),
                        extractSummary = PluginPodcastDetail::podcast,
                    )
                }
            }.onFailure { err ->
                updatePodcastPaginationState(key) {
                    it.copy(
                        isLoadingMoreSongs = false,
                        songsLoadMoreError = ErrorMessages.formatDetailLoadError(err, getString),
                    )
                }
            }
        }
    }

    fun updatePodcastPaginationState(
        key: DetailRouteKey,
        transform: (PluginTrackListPaginationState) -> PluginTrackListPaginationState,
    ) {
        podcastPaginationStates.update { map ->
            val current = map[key] ?: PluginTrackListPaginationState()
            RouteDetailStateCache.putBounded(map, key, transform(current), BROWSE_DETAIL_CACHE_LIMIT)
        }
    }

    private fun launchAlbumRefresh(key: DetailRouteKey, force: Boolean = false) = detailRefreshEngine.launch(
        type = DetailRefreshEngine.DetailType.ALBUM,
        key = key,
        force = force,
        cache = albumDetailCache,
        readCached = { serverId, albumId ->
            if (!usesRoomDetailMirror(serverId)) null else libraryRepository.getAlbumDetail(serverId, albumId)
        },
        refresh = { serverId, albumId ->
            if (serverId.isPluginId && !usesRoomDetailMirror(serverId)) {
                val snap = albumDetailCache.snapshot(key, AlbumWithSongs::album)
                val seed = when {
                    snap.detail?.album != null && snap.summary != null -> mergeAlbumMetadata(snap.detail.album, snap.summary)
                    snap.detail?.album != null -> snap.detail.album
                    snap.summary != null -> snap.summary
                    else -> Album(id = albumId, serverId = serverId, title = albumId, displayArtist = "")
                }
                sourceRegistry?.getAlbumDetail(serverId, seed)?.map { raw ->
                    albumSongsLoadMoreJobs.remove(key)?.cancel()
                    updateAlbumPaginationState(key) { PluginTrackListPaginationState.fromInitialAlbumDetail(raw) }
                    val detail = raw.toAlbumWithSongs()
                    val lib = currentPluginLibraryState()
                    val isKnownSaved = lib.serverId == serverId && lib.isAlbumSaved(albumId)
                    val checkedSaved = if (lib.serverId == serverId && lib.isLoggedIn && lib.capabilities.supportsCollectionSaveMutation) {
                        val savedKey = SavedCheckKey(serverId, lib.authRevision, PluginCollectionType.ALBUM, albumId)
                        savedCheckCache.checkOrJoin(savedKey, CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)) {
                            runSuspendCatching { sourceRegistry.checkCollectionSaved(serverId, PluginCollectionType.ALBUM, albumId).getOrNull() }.getOrNull()
                        }
                    } else null
                    val effectiveSaved = checkedSaved ?: (detail.album.isStarred || isKnownSaved)
                    if (effectiveSaved != detail.album.isStarred) detail.copy(album = detail.album.copy(isStarred = effectiveSaved)) else detail
                } ?: Result.failure(IllegalStateException("Plugin runtime unavailable"))
            } else {
                libraryRepository.refreshAlbumDetail(serverId, albumId)
            }
        },
        isFreshInLedger = { serverId, albumId ->
            if (!usesRoomDetailMirror(serverId)) false else libraryRepository.isAlbumDetailFresh(serverId, albumId)
        },
        isDetailComplete = { detail ->
            if (detail.album.serverId.isPluginId && !usesRoomDetailMirror(detail.album.serverId)) {
                detail.songs.isNotEmpty()
            } else if (!detail.album.serverId.isLocalFolderId && detail.songs.isEmpty()) {
                false
            } else {
                val summaryAlbum = albumDetailCache.snapshot(key, AlbumWithSongs::album).summary ?: detail.album
                when (classifyAlbumCacheCompleteness(summaryAlbum, detail)) {
                    is AlbumCacheCompleteness.Complete,
                    is AlbumCacheCompleteness.UnknownCompleteness,
                    -> true
                    is AlbumCacheCompleteness.Partial,
                    AlbumCacheCompleteness.Empty,
                    -> false
                }
            }
        },
        hasDisplayableContent = { it.songs.isNotEmpty() },
        summary = AlbumWithSongs::album,
        matchesRoute = { it.serverId == key.serverId && it.id == key.entityId },
        starOverlay = albumStarOverlay,
        extractStarred = { it.album.isStarred },
        withStarred = { detail, starred -> detail.copy(album = detail.album.copy(isStarred = starred)) },
        reconcileBeforeCommit = { incoming ->
            val latestCached = albumDetailCache.snapshot(key, AlbumWithSongs::album).let { snap ->
                when {
                    snap.detail?.album != null && snap.summary != null -> mergeAlbumMetadata(snap.detail.album, snap.summary)
                    else -> snap.detail?.album ?: snap.summary
                }
            }
            if (latestCached == null) incoming
            else mergeAlbumMetadata(incoming.album, latestCached).let { merged ->
                if (merged == incoming.album) incoming else incoming.copy(album = merged)
            }
        },
        inMemoryFreshTtlMs = {
            if (!usesRoomDetailMirror(key.serverId)) CacheRuntimePolicy.ttlMs(CacheResourceKind.ALBUM_TRACKS) else 0L
        },
    )

    private fun launchArtistRefresh(key: DetailRouteKey, force: Boolean = false) = detailRefreshEngine.launch(
        type = DetailRefreshEngine.DetailType.ARTIST,
        key = key,
        force = force,
        cache = artistDetailCache,
        readCached = { serverId, artistId ->
            if (!usesRoomDetailMirror(serverId)) null else libraryRepository.getArtistDetail(serverId, artistId)
        },
        refresh = { serverId, artistId ->
            if (serverId.isPluginId && !usesRoomDetailMirror(serverId)) {
                val cachedArtist = artistDetailCache.snapshot(key, ArtistWithAlbums::artist)
                    .let { it.detail?.artist ?: it.summary }
                    ?: Artist(id = artistId, serverId = serverId, name = artistId)
                val knownFollowed = resolveKnownFollowedArtist(serverId, artistId)
                val seed = if (knownFollowed != null) {
                    mergeArtistSummary(existing = cachedArtist, incoming = knownFollowed)
                } else {
                    cachedArtist
                }
                sourceRegistry?.getArtistDetail(serverId, seed)?.map { detail ->
                    val lib = currentPluginLibraryState()
                    val isKnownFollowed = lib.serverId == serverId && lib.isArtistFollowed(artistId)
                    val checkedFollowed = if (lib.serverId == serverId &&
                        lib.isLoggedIn &&
                        lib.capabilities.supportsCollectionSaveMutation
                    ) {
                        val savedKey = SavedCheckKey(
                            serverId = serverId,
                            authRevision = lib.authRevision,
                            type = PluginCollectionType.ARTIST,
                            entityId = artistId,
                        )
                        savedCheckCache.checkOrJoin(
                            key = savedKey,
                            ttlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS),
                        ) {
                            runSuspendCatching {
                                sourceRegistry.checkCollectionSaved(serverId, PluginCollectionType.ARTIST, artistId).getOrNull()
                            }.getOrNull()
                        }
                    } else {
                        null
                    }
                    val effectiveFollowed = checkedFollowed ?: (detail.artist.isStarred || isKnownFollowed)
                    artistAlbumsLoadMoreJobs.remove(key)?.cancel()
                    artistSongsLoadMoreJobs.remove(key)?.cancel()
                    val initialPagination = PluginArtistPaginationState.fromInitialDetail(detail)
                    updateArtistPaginationState(key) { initialPagination }
                    ArtistWithAlbums(
                        artist = if (effectiveFollowed != detail.artist.isStarred) {
                            detail.artist.copy(isStarred = effectiveFollowed)
                        } else {
                            detail.artist
                        },
                        albums = detail.albums.items.distinctBy { it.id }.toImmutableList(),
                    )
                } ?: Result.failure(IllegalStateException("Plugin runtime unavailable"))
            } else {
                libraryRepository.refreshArtistDetail(serverId, artistId)
            }
        },
        isFreshInLedger = { serverId, artistId ->
            if (!usesRoomDetailMirror(serverId)) false else libraryRepository.isArtistDetailFresh(serverId, artistId)
        },
        isDetailComplete = { detail ->
            detail.artist.serverId.isLocalFolderId ||
                detail.albums.isNotEmpty() ||
                detail.artist.albumCount == 0
        },
        hasDisplayableContent = { it.albums.isNotEmpty() },
        summary = ArtistWithAlbums::artist,
        matchesRoute = { it.serverId == key.serverId && it.id == key.entityId },
        starOverlay = artistStarOverlay,
        extractStarred = { it.artist.isStarred },
        withStarred = { detail, starred -> detail.copy(artist = detail.artist.copy(isStarred = starred)) },
        reconcileBeforeCommit = { incoming ->
            if (!key.serverId.isPluginId) {
                incoming
            } else {
                val latestCached = artistDetailCache.snapshot(key, ArtistWithAlbums::artist)
                    .let { it.detail?.artist ?: it.summary }
                val extrasAvatar = artistExtrasCoordinator
                    .observeArtistExtras(key.serverId, key.entityId)
                    .value
                    .artistAvatarUrl
                    ?.takeUnless(String::isBlank)
                val followedArtist = resolveKnownFollowedArtist(key.serverId, key.entityId)
                var mergedArtist = incoming.artist
                if (latestCached != null) {
                    mergedArtist = mergeArtistSummary(existing = mergedArtist, incoming = latestCached)
                }
                if (followedArtist != null) {
                    mergedArtist = mergeArtistSummary(existing = mergedArtist, incoming = followedArtist)
                }
                if (extrasAvatar != null) {
                    mergedArtist = mergedArtist.withHydratedArtworkIfMissing(extrasAvatar)
                }
                if (mergedArtist == incoming.artist) incoming else incoming.copy(artist = mergedArtist)
            }
        },
        inMemoryFreshTtlMs = {
            if (!usesRoomDetailMirror(key.serverId)) CacheRuntimePolicy.ttlMs(CacheResourceKind.ARTIST_ALBUMS) else 0L
        },
    )

    fun launchPlaylistRefresh(key: DetailRouteKey, force: Boolean = false) = detailRefreshEngine.launch(
        type = DetailRefreshEngine.DetailType.PLAYLIST,
        key = key,
        force = force,
        cache = playlistDetailCache,
        readCached = { serverId, playlistId ->
            if (isRemotePluginPlaylist(serverId, playlistId)) {
                null
            } else {
                libraryRepository.getPlaylistDetail(serverId, playlistId)
            }
        },
        refresh = { serverId, playlistId ->
            if (isRemotePluginPlaylist(serverId, playlistId)) {
                val expectedAuthRevision = currentPluginLibraryState()
                    .takeIf { it.serverId == serverId }
                    ?.authRevision
                val seed = playlistDetailCache.snapshot(key, PlaylistWithSongs::playlist).summary
                    ?: Playlist(id = playlistId, serverId = serverId, name = playlistId)
                sourceRegistry?.getPlaylistDetail(serverId, seed)?.map { raw ->
                    playlistSongsLoadMoreJobs.remove(key)?.cancel()
                    val initialPagination = PluginTrackListPaginationState.fromInitialPlaylistDetail(raw)
                    updatePlaylistPaginationState(key) { initialPagination }
                    val isPaginationComplete = initialPagination.songsIsEnd &&
                        (raw.songsIsEnd || raw.songs.isNotEmpty() || raw.playlist.songCount == 0)
                    val libraryKnownCount = currentPluginLibraryState()
                        .knownPlaylistSongCount(serverId, playlistId) ?: 0
                    val syncedCount = resolveSyncedPluginPlaylistSongCount(
                        existingCount = maxOf(seed.songCount, libraryKnownCount),
                        reportedCount = raw.playlist.songCount,
                        loadedCount = raw.songs.size,
                        isPaginationComplete = isPaginationComplete,
                    )
                    onPluginPlaylistSongCountSynced(
                        serverId,
                        playlistId,
                        syncedCount,
                        isPaginationComplete,
                        expectedAuthRevision,
                    )
                    val detail = raw.toPlaylistWithSongs()
                    if (detail.playlist.songCount == syncedCount) {
                        detail
                    } else {
                        detail.copy(playlist = detail.playlist.copy(songCount = syncedCount))
                    }
                } ?: Result.failure(IllegalStateException("Plugin runtime unavailable"))
            } else {
                libraryRepository.refreshPlaylistDetail(serverId, playlistId)
            }
        },
        isFreshInLedger = { serverId, playlistId ->
            if (isRemotePluginPlaylist(serverId, playlistId)) {
                false
            } else {
                libraryRepository.isPlaylistDetailFresh(serverId, playlistId)
            }
        },
        isDetailComplete = { detail ->
            detail.playlist.serverId.isLocalFolderId ||
                detail.playlist.isDevicePlaylist ||
                detail.playlist.songCount == 0 ||
                (isRemotePluginPlaylist(detail.playlist.serverId, detail.playlist.id) && detail.songs.isNotEmpty()) ||
                (detail.songs.isNotEmpty() && detail.songs.size >= detail.playlist.songCount)
        },
        hasDisplayableContent = { it.songs.isNotEmpty() },
        summary = PlaylistWithSongs::playlist,
        matchesRoute = { it.serverId == key.serverId && it.id == key.entityId },
        inMemoryFreshTtlMs = {
            if (isRemotePluginPlaylist(key.serverId, key.entityId)) {
                CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
            } else {
                0L
            }
        },
    )

    private fun launchPodcastRefresh(key: DetailRouteKey, force: Boolean = false) = detailRefreshEngine.launch(
        type = DetailRefreshEngine.DetailType.PODCAST,
        key = key,
        force = force,
        cache = podcastDetailCache,
        readCached = { _, _ -> null },
        refresh = { serverId, podcastId ->
            if (serverId.isPluginId) {
                val seed = podcastDetailCache.snapshot(key, PluginPodcastDetail::podcast).summary
                    ?: Podcast(id = podcastId, title = podcastId, serverId = serverId)
                val sortOrder = podcastSortOrders.value[key] ?: PodcastEpisodeSortOrder.NEWEST_FIRST
                sourceRegistry?.getPodcastDetail(
                    serverId = serverId,
                    podcast = seed,
                    page = 1,
                    sortOrder = sortOrder,
                )?.map { raw ->
                    podcastEpisodesLoadMoreJobs.remove(key)?.cancel()
                    val initialPagination = PluginTrackListPaginationState.fromInitialPodcastDetail(raw)
                    updatePodcastPaginationState(key) { initialPagination }
                    val lib = currentPluginLibraryState()
                    val normalizedPodcast = if (raw.podcast.serverId == null) {
                        raw.podcast.copy(serverId = serverId)
                    } else {
                        raw.podcast
                    }
                    val isKnownSubscribed = lib.serverId == serverId && lib.isPodcastSubscribed(podcastId)
                    val checkedSubscribed = if (lib.serverId == serverId &&
                        lib.isLoggedIn &&
                        lib.capabilities.supportsCollectionSaveMutation
                    ) {
                        val savedKey = SavedCheckKey(
                            serverId = serverId,
                            authRevision = lib.authRevision,
                            type = PluginCollectionType.PODCAST,
                            entityId = podcastId,
                        )
                        savedCheckCache.checkOrJoin(
                            key = savedKey,
                            ttlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS),
                        ) {
                            runSuspendCatching {
                                sourceRegistry.checkPodcastSubscribed(serverId, normalizedPodcast).getOrNull()
                            }.getOrNull()
                        }
                    } else {
                        null
                    }
                    val effectiveSubscribed = checkedSubscribed ?: (normalizedPodcast.subscribed || isKnownSubscribed)
                    if (checkedSubscribed != null) {
                        updatePluginLibraryState { cur ->
                            if (cur.serverId == serverId) {
                                cur.withPodcastSubscribedOverride(podcastId, checkedSubscribed)
                            } else {
                                cur
                            }
                        }
                    }
                    if (effectiveSubscribed != normalizedPodcast.subscribed || raw.podcast.serverId == null) {
                        raw.copy(podcast = normalizedPodcast.copy(subscribed = effectiveSubscribed))
                    } else {
                        raw
                    }
                } ?: Result.failure(IllegalStateException("Plugin runtime unavailable"))
            } else {
                Result.failure(
                    UnsupportedOperationException(getString(R.string.bm_podcast_unsupported_source, emptyArray())),
                )
            }
        },
        isFreshInLedger = { _, _ -> false },
        isDetailComplete = { detail -> detail.episodes.isNotEmpty() },
        hasDisplayableContent = { it.episodes.isNotEmpty() },
        summary = PluginPodcastDetail::podcast,
        matchesRoute = { (it.serverId == null || it.serverId == key.serverId) && it.id == key.entityId },
        inMemoryFreshTtlMs = {
            if (key.serverId.isPluginId) CacheRuntimePolicy.ttlMs(CacheResourceKind.HOME_DYNAMIC_FEED) else 0L
        },
    )

    suspend fun awaitPendingDetailRefreshes() {
        detailRefreshEngine.awaitPending()
    }

    internal suspend fun awaitPendingArtistExtrasForTest() {
        artistExtrasCoordinator.awaitPendingForTest()
    }

    fun cancelDetailRefreshJobs() {
        detailRefreshEngine.cancelAll()
        artistExtrasCoordinator.cancelAll()
        pluginArtistSectionsCoordinator.cancelAll()
        artistAlbumsLoadMoreJobs.values.forEach { it.cancel() }; artistAlbumsLoadMoreJobs.clear()
        artistSongsLoadMoreJobs.values.forEach { it.cancel() }; artistSongsLoadMoreJobs.clear()
        playlistSongsLoadMoreJobs.values.forEach { it.cancel() }; playlistSongsLoadMoreJobs.clear()
        albumSongsLoadMoreJobs.values.forEach { it.cancel() }; albumSongsLoadMoreJobs.clear()
        podcastEpisodesLoadMoreJobs.values.forEach { it.cancel() }; podcastEpisodesLoadMoreJobs.clear()
    }

    fun clearAllCachesAndPagination() {
        cancelDetailRefreshJobs()
        artistExtrasCoordinator.clearAll()
        pluginArtistSectionsCoordinator.clearAll()
        savedCheckCache.clear()
        albumDetailCache.clear()
        artistDetailCache.clear()
        playlistDetailCache.clear()
        podcastDetailCache.clear()
        artistPaginationStates.value = emptyMap()
        playlistPaginationStates.value = emptyMap()
        albumPaginationStates.value = emptyMap()
        podcastPaginationStates.value = emptyMap()
        podcastSortOrders.value = emptyMap()
    }

    fun clearCatalogCachesOnly() {
        cancelDetailRefreshJobs()
        artistExtrasCoordinator.clearAll()
        pluginArtistSectionsCoordinator.clearAll()
        albumDetailCache.clear()
        artistDetailCache.clear()
        playlistDetailCache.clear()
    }

    fun resetSessionState() {
        clearAllCachesAndPagination()
        synchronized(detailRefreshEngine.commitLock) {
            albumStarOverlay.clear()
            artistStarOverlay.clear()
        }
    }
}
