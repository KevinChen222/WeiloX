package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.recommendations.DailyRecommendationStore
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastController
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.model.podcastEpisodeMeta
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.source.PluginPodcastDetail
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.ui.AlbumPlaybackNotice
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.AlbumQuickPlayResolution
import com.amplayer.navidrome.ui.AppToastBridge
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.LibraryPlayIntentCoordinator
import com.amplayer.navidrome.ui.ListenNowLoader
import com.amplayer.navidrome.ui.ListenNowSectionsState
import com.amplayer.navidrome.ui.PlaylistQuickPlayMode
import com.amplayer.navidrome.ui.PluginMutationNotice
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.common.resolveEpisodeResumePositionMs
import com.amplayer.navidrome.ui.plugin.PLUGIN_PLAYBACK_MAX_PAGES
import com.amplayer.navidrome.ui.plugin.PLUGIN_PLAYBACK_MAX_TRACKS
import com.amplayer.navidrome.ui.plugin.PluginTrackListPaginationState
import com.amplayer.navidrome.ui.plugin.collectBoundedPluginSongs
import com.amplayer.navidrome.ui.plugin.resolveSyncedPluginPlaylistSongCount
import com.amplayer.navidrome.ui.resolveAlbumQuickPlay
import com.amplayer.navidrome.util.runCatchingCancellable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.random.Random

/**
 * Coordinates album, playlist, liked-songs, Daily Recommendations, and podcast playback intents,
 * bounded multi-page plugin playback expansion, and recently-played shelf recording.
 */
internal class QuickPlayQueueCoordinator(
    private val scope: CoroutineScope,
    private val activeServer: StateFlow<ServerConfig?>,
    private val libraryRepository: LibraryRepository,
    private val playbackController: PlaybackController,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val listenNowSections: MutableStateFlow<ListenNowSectionsState>,
    private val detailCoordinator: DetailRouteCoordinator,
    private val pluginCoordinator: PluginLibraryCoordinator,
    private val sourceRegistry: SourceRegistry?,
    private val snapshotStorage: PluginSnapshotStorageController?,
    private val dailyRecommendationStore: DailyRecommendationStore?,
    private val clockMs: () -> Long,
    private val emitMutationNotice: (PluginMutationNotice) -> Unit,
    private val getString: (Int, Array<out Any>) -> String = { id, _ -> id.toString() },
    private val subsonicApiClient: SubsonicApiClient? = null,
    private val isOfflineMode: () -> Boolean = { false },
) {
    val playIntentCoordinator = LibraryPlayIntentCoordinator(scope)
    private val recentPlayedItemsByServer = HashMap<ServerId, ImmutableList<HomeShelfItem>>()

    private val _albumPlaybackNotices = Channel<AlbumPlaybackNotice>(Channel.BUFFERED)
    val albumPlaybackNotices: Flow<AlbumPlaybackNotice> = _albumPlaybackNotices.receiveAsFlow()

    fun cancelAll() {
        playIntentCoordinator.cancelAll()
    }

    suspend fun awaitPendingPlayFetches() {
        playIntentCoordinator.awaitPendingFetches()
    }

    fun restoreRecentPlayedItemsForServer(serverId: ServerId) {
        val recorded = recentPlayedItemsByServer[serverId] ?: return
        if (recorded.isEmpty()) return
        listenNowSections.update { current ->
            if (current.recentItems == recorded) current else current.copy(recentItems = recorded)
        }
    }

    fun playAlbum(album: Album, songs: List<Song>, startIndex: Int = 0, shuffle: Boolean = false) {
        if (songs.isEmpty()) return
        val key = DetailRouteKey(serverId = album.serverId, entityId = album.id)
        val pagination = if (album.serverId.isPluginId) detailCoordinator.albumPaginationSnapshot(key) else null
        if (!album.serverId.isPluginId ||
            sourceRegistry == null ||
            pagination?.hasMoreSongs != true ||
            songs.size >= PLUGIN_PLAYBACK_MAX_TRACKS
        ) {
            playIntentCoordinator.commitDirectReplace {
                commitPlayAlbum(
                    album = album,
                    songs = songs,
                    startIndex = startIndex,
                    shuffle = shuffle,
                )
            }
            return
        }
        val epoch = sessionCoordinator.currentEpoch()
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, album.serverId) }
        playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = isSessionCurrent,
            fetch = {
                expandPluginAlbumForPlayback(
                    album = album,
                    initialSongs = songs,
                    epoch = epoch,
                    isSessionCurrent = isSessionCurrent,
                )
            },
            onCommit = { expanded ->
                val resolvedSongs = expanded?.songs?.takeIf { it.isNotEmpty() } ?: songs
                commitPlayAlbum(
                    album = expanded?.album ?: album,
                    songs = resolvedSongs,
                    startIndex = startIndex.coerceIn(0, resolvedSongs.lastIndex),
                    shuffle = shuffle,
                )
            },
        )
    }

    fun playAlbumByFetch(
        album: Album,
        mode: AlbumQuickPlayMode = AlbumQuickPlayMode.PLAY_NOW,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, album.serverId) }
        val fetchResolution: suspend () -> AlbumQuickPlayResolution = {
            if (album.serverId.isPluginId) {
                val refreshed = expandPluginAlbumForPlayback(
                    album = album,
                    initialSongs = null,
                    epoch = epoch,
                    isSessionCurrent = isSessionCurrent,
                )
                resolveAlbumQuickPlay(
                    summaryAlbum = album,
                    refreshed = refreshed,
                    cached = null,
                )
            } else {
                val refreshed = libraryRepository.refreshAlbumDetail(album.serverId, album.id).getOrNull()
                val cached = if (refreshed?.songs.isNullOrEmpty() && isSessionCurrent()) {
                    libraryRepository.observeAlbumDetail(album.serverId, album.id).firstOrNull()
                } else {
                    null
                }
                resolveAlbumQuickPlay(
                    summaryAlbum = album,
                    refreshed = refreshed,
                    cached = cached,
                )
            }
        }
        when (mode) {
            AlbumQuickPlayMode.PLAY_NOW,
            AlbumQuickPlayMode.SHUFFLE,
            -> playIntentCoordinator.launchReplaceFetch(
                isSessionCurrent = isSessionCurrent,
                fetch = fetchResolution,
                onCommit = { resolution ->
                    if (resolution.songs.isNotEmpty()) {
                        commitPlayAlbum(
                            album = album,
                            songs = resolution.songs,
                            startIndex = 0,
                            shuffle = mode == AlbumQuickPlayMode.SHUFFLE,
                        )
                    }
                    resolution.notice?.let { _albumPlaybackNotices.trySend(it) }
                },
            )
            AlbumQuickPlayMode.PLAY_NEXT,
            AlbumQuickPlayMode.PLAY_LATER,
            -> playIntentCoordinator.launchAdditiveFetch(
                isSessionCurrent = isSessionCurrent,
                fetch = fetchResolution,
                onCommit = { resolution ->
                    if (resolution.songs.isNotEmpty()) {
                        when (mode) {
                            AlbumQuickPlayMode.PLAY_NEXT -> playAlbumNext(resolution.songs)
                            AlbumQuickPlayMode.PLAY_LATER -> playbackController.playLater(resolution.songs)
                            AlbumQuickPlayMode.PLAY_NOW,
                            AlbumQuickPlayMode.SHUFFLE,
                            -> Unit
                        }
                    }
                    resolution.notice?.let { _albumPlaybackNotices.trySend(it) }
                },
            )
        }
    }

    fun playPlaylist(playlist: Playlist, songs: List<Song>, startIndex: Int = 0, shuffle: Boolean = false) {
        if (songs.isEmpty()) return
        val key = DetailRouteKey(serverId = playlist.serverId, entityId = playlist.id)
        val isRemotePlugin = isRemotePluginPlaylist(playlist.serverId, playlist.id)
        val pagination = if (isRemotePlugin) detailCoordinator.playlistPaginationSnapshot(key) else null
        if (!isRemotePlugin ||
            sourceRegistry == null ||
            pagination?.hasMoreSongs != true ||
            songs.size >= PLUGIN_PLAYBACK_MAX_TRACKS
        ) {
            playIntentCoordinator.commitDirectReplace {
                commitPlayPlaylist(
                    playlist = playlist,
                    songs = songs,
                    startIndex = startIndex,
                    shuffle = shuffle,
                )
            }
            return
        }
        val epoch = sessionCoordinator.currentEpoch()
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, playlist.serverId) }
        playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = isSessionCurrent,
            fetch = {
                expandPluginPlaylistForPlayback(
                    playlist = playlist,
                    initialSongs = songs,
                    epoch = epoch,
                    isSessionCurrent = isSessionCurrent,
                )
            },
            onCommit = { expanded ->
                val resolvedSongs = expanded?.songs?.takeIf { it.isNotEmpty() } ?: songs
                commitPlayPlaylist(
                    playlist = expanded?.playlist ?: playlist,
                    songs = resolvedSongs,
                    startIndex = startIndex.coerceIn(0, resolvedSongs.lastIndex),
                    shuffle = shuffle,
                )
            },
        )
    }

    fun playPlaylistByFetch(
        playlist: Playlist,
        mode: PlaylistQuickPlayMode,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, playlist.serverId) }
        val fetchDetail: suspend () -> PlaylistWithSongs? = {
            if (isRemotePluginPlaylist(playlist.serverId, playlist.id)) {
                expandPluginPlaylistForPlayback(
                    playlist = playlist,
                    initialSongs = null,
                    epoch = epoch,
                    isSessionCurrent = isSessionCurrent,
                )
            } else {
                libraryRepository.refreshPlaylistDetail(playlist.serverId, playlist.id).getOrNull()
                    ?: if (isSessionCurrent()) {
                        libraryRepository.observePlaylistDetail(playlist.serverId, playlist.id).firstOrNull()
                    } else {
                        null
                    }
            }
        }
        when (mode) {
            PlaylistQuickPlayMode.PLAY_NOW,
            PlaylistQuickPlayMode.SHUFFLE,
            -> playIntentCoordinator.launchReplaceFetch(
                isSessionCurrent = isSessionCurrent,
                fetch = fetchDetail,
                onCommit = { detail ->
                    val songs = detail?.songs.orEmpty()
                    if (songs.isNotEmpty()) {
                        commitPlayPlaylist(
                            playlist = detail?.playlist ?: playlist,
                            songs = songs,
                            startIndex = 0,
                            shuffle = mode == PlaylistQuickPlayMode.SHUFFLE,
                        )
                    }
                },
            )
            PlaylistQuickPlayMode.PLAY_NEXT,
            PlaylistQuickPlayMode.PLAY_LATER,
            -> playIntentCoordinator.launchAdditiveFetch(
                isSessionCurrent = isSessionCurrent,
                fetch = fetchDetail,
                onCommit = { detail ->
                    val songs = detail?.songs.orEmpty()
                    if (songs.isNotEmpty()) {
                        when (mode) {
                            PlaylistQuickPlayMode.PLAY_NEXT -> playAlbumNext(songs)
                            PlaylistQuickPlayMode.PLAY_LATER -> playbackController.playLater(songs)
                            PlaylistQuickPlayMode.PLAY_NOW,
                            PlaylistQuickPlayMode.SHUFFLE,
                            -> Unit
                        }
                    }
                },
            )
        }
    }

    suspend fun shuffleFavoriteSongs(serverId: ServerId): Boolean {
        val epoch = sessionCoordinator.currentEpoch()
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, serverId) }
        return playIntentCoordinator.runSuspendReplace(
            isSessionCurrent = isSessionCurrent,
            fetch = {
                if (serverId.isPluginId) {
                    expandPluginLikedSongsForPlayback(
                        serverId = serverId,
                        epoch = epoch,
                        isSessionCurrent = isSessionCurrent,
                    )
                } else {
                    libraryRepository.observeStarred(serverId).firstOrNull()?.songs.orEmpty()
                }
            },
            onCommit = { starredSongs ->
                if (starredSongs.isEmpty()) {
                    false
                } else {
                    commitPlaySongs(starredSongs, shuffle = true)
                    true
                }
            },
        )
    }

    fun playPluginLikedSongs(
        songs: List<Song>,
        startIndex: Int = 0,
        shuffle: Boolean = false,
    ) {
        if (songs.isEmpty()) return
        val serverId = songs.first().serverId
        val state = pluginCoordinator.pluginLibraryState.value
        val hasMore = serverId.isPluginId &&
            sourceRegistry != null &&
            state.serverId == serverId &&
            !state.likedSongsEnd &&
            state.likedSongsPage > 0 &&
            songs.size < PLUGIN_PLAYBACK_MAX_TRACKS
        if (!hasMore) {
            playSongs(songs = songs, startIndex = startIndex, shuffle = shuffle)
            return
        }
        val epoch = sessionCoordinator.currentEpoch()
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, serverId) }
        playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = isSessionCurrent,
            fetch = {
                expandPluginLikedSongsForPlayback(
                    serverId = serverId,
                    epoch = epoch,
                    isSessionCurrent = isSessionCurrent,
                )
            },
            onCommit = { expandedSongs ->
                val resolved = expandedSongs.ifEmpty { songs }
                commitPlaySongs(
                    songs = resolved,
                    startIndex = startIndex.coerceIn(0, resolved.lastIndex),
                    shuffle = shuffle,
                )
            },
        )
    }

    private suspend fun expandPluginPlaylistForPlayback(
        playlist: Playlist,
        initialSongs: List<Song>?,
        epoch: Long,
        isSessionCurrent: () -> Boolean,
    ): PlaylistWithSongs? {
        val registry = sourceRegistry
            ?: return initialSongs?.let { PlaylistWithSongs(playlist = playlist, songs = it.toImmutableList()) }
        val key = DetailRouteKey(serverId = playlist.serverId, entityId = playlist.id)
        val expectedAuthRevision = pluginCoordinator.pluginLibraryState.value
            .takeIf { it.serverId == playlist.serverId }
            ?.authRevision
        detailCoordinator.cancelPlaylistSongsLoadMore(key)

        val cachedDetail = detailCoordinator.playlistDetailCache.snapshot(key, PlaylistWithSongs::playlist).detail
        val cachedPagination = detailCoordinator.playlistPaginationSnapshot(key)

        var resolvedPlaylist: Playlist
        val startSongs: ImmutableList<Song>
        val startPagination: PluginTrackListPaginationState
        if (initialSongs != null) {
            resolvedPlaylist = cachedDetail?.playlist ?: playlist
            startSongs = if (cachedDetail != null && cachedDetail.songs.size >= initialSongs.size) {
                cachedDetail.songs
            } else {
                initialSongs.toImmutableList()
            }
            startPagination = cachedPagination ?: PluginTrackListPaginationState(songsPage = 1, songsIsEnd = true)
        } else if (cachedDetail != null && cachedDetail.songs.isNotEmpty() && cachedPagination != null) {
            resolvedPlaylist = cachedDetail.playlist
            startSongs = cachedDetail.songs
            startPagination = cachedPagination
        } else {
            val firstPage = runCatchingCancellable {
                registry.getPlaylistDetail(playlist.serverId, playlist, page = 1).getOrThrow()
            }.getOrNull() ?: return null
            if (!isSessionCurrent()) return null
            startSongs = firstPage.songs
            startPagination = PluginTrackListPaginationState.fromInitialPlaylistDetail(firstPage)
            val isFirstPageComplete = startPagination.songsIsEnd &&
                (firstPage.songsIsEnd || firstPage.songs.isNotEmpty() || firstPage.playlist.songCount == 0)
            val libraryKnownCount = pluginCoordinator.pluginLibraryState.value
                .knownPlaylistSongCount(playlist.serverId, playlist.id) ?: 0
            val syncedCount = resolveSyncedPluginPlaylistSongCount(
                existingCount = maxOf(playlist.songCount, libraryKnownCount),
                reportedCount = firstPage.playlist.songCount,
                loadedCount = firstPage.songs.size,
                isPaginationComplete = isFirstPageComplete,
            )
            resolvedPlaylist = firstPage.playlist.copy(songCount = syncedCount)
            detailCoordinator.playlistDetailCache.putDetail(
                key = key,
                detail = PlaylistWithSongs(playlist = resolvedPlaylist, songs = startSongs),
                extractSummary = PlaylistWithSongs::playlist,
            )
            detailCoordinator.updatePlaylistPaginationState(key) { startPagination }
            pluginCoordinator.syncPlaylistSongCount(
                serverId = playlist.serverId,
                playlistId = playlist.id,
                songCount = syncedCount,
                isComplete = isFirstPageComplete,
                expectedAuthRevision = expectedAuthRevision,
            )
        }

        if (!startPagination.hasMoreSongs || startSongs.size >= PLUGIN_PLAYBACK_MAX_TRACKS) {
            if (startPagination.songsIsEnd && startSongs.isNotEmpty()) {
                val syncedCount = resolveSyncedPluginPlaylistSongCount(
                    existingCount = resolvedPlaylist.songCount,
                    reportedCount = resolvedPlaylist.songCount,
                    loadedCount = startSongs.size,
                    isPaginationComplete = true,
                )
                if (resolvedPlaylist.songCount != syncedCount) {
                    resolvedPlaylist = resolvedPlaylist.copy(songCount = syncedCount)
                }
                pluginCoordinator.syncPlaylistSongCount(
                    serverId = playlist.serverId,
                    playlistId = playlist.id,
                    songCount = syncedCount,
                    isComplete = true,
                    expectedAuthRevision = expectedAuthRevision,
                )
            }
            return PlaylistWithSongs(playlist = resolvedPlaylist, songs = startSongs)
        }

        detailCoordinator.updatePlaylistPaginationState(key) {
            it.copy(isLoadingMoreSongs = true, songsLoadMoreError = null)
        }
        try {
            val expanded = collectBoundedPluginSongs(
                initialSongs = startSongs,
                initialPagination = startPagination,
                maxPages = PLUGIN_PLAYBACK_MAX_PAGES,
                maxTracks = PLUGIN_PLAYBACK_MAX_TRACKS,
                isStillCurrent = isSessionCurrent,
                fetchPage = { page ->
                    registry.getPlaylistSongs(
                        serverId = playlist.serverId,
                        playlist = resolvedPlaylist,
                        page = page,
                    )
                },
                onPageMerged = { merged, nextPagination ->
                    if (!isSessionCurrent()) return@collectBoundedPluginSongs
                    val libraryKnownCount = pluginCoordinator.pluginLibraryState.value
                        .knownPlaylistSongCount(playlist.serverId, playlist.id) ?: 0
                    val updatedCount = resolveSyncedPluginPlaylistSongCount(
                        existingCount = maxOf(resolvedPlaylist.songCount, libraryKnownCount),
                        reportedCount = resolvedPlaylist.songCount,
                        loadedCount = merged.size,
                        isPaginationComplete = nextPagination.songsIsEnd,
                    )
                    resolvedPlaylist = resolvedPlaylist.copy(songCount = updatedCount)
                    detailCoordinator.playlistDetailCache.putDetail(
                        key = key,
                        detail = PlaylistWithSongs(playlist = resolvedPlaylist, songs = merged),
                        extractSummary = PlaylistWithSongs::playlist,
                    )
                    pluginCoordinator.syncPlaylistSongCount(
                        serverId = playlist.serverId,
                        playlistId = playlist.id,
                        songCount = updatedCount,
                        isComplete = nextPagination.songsIsEnd,
                        expectedAuthRevision = expectedAuthRevision,
                    )
                    val keepSpinning = nextPagination.hasMoreSongs &&
                        nextPagination.songsPage < PLUGIN_PLAYBACK_MAX_PAGES &&
                        merged.size < PLUGIN_PLAYBACK_MAX_TRACKS
                    detailCoordinator.updatePlaylistPaginationState(key) {
                        nextPagination.copy(isLoadingMoreSongs = keepSpinning)
                    }
                },
            )
            return PlaylistWithSongs(playlist = resolvedPlaylist, songs = expanded.songs)
        } finally {
            if (sessionCoordinator.isSessionCurrent(epoch, playlist.serverId)) {
                detailCoordinator.updatePlaylistPaginationState(key) {
                    if (it.isLoadingMoreSongs) it.copy(isLoadingMoreSongs = false) else it
                }
            }
        }
    }

    private suspend fun expandPluginAlbumForPlayback(
        album: Album,
        initialSongs: List<Song>?,
        epoch: Long,
        isSessionCurrent: () -> Boolean,
    ): AlbumWithSongs? {
        val registry = sourceRegistry
            ?: return initialSongs?.let { AlbumWithSongs(album = album, songs = it.toImmutableList()) }
        val key = DetailRouteKey(serverId = album.serverId, entityId = album.id)
        detailCoordinator.cancelAlbumSongsLoadMore(key)

        val cachedDetail = detailCoordinator.albumDetailCache.snapshot(key, AlbumWithSongs::album).detail
        val cachedPagination = detailCoordinator.albumPaginationSnapshot(key)

        var resolvedAlbum: Album
        val startSongs: ImmutableList<Song>
        val startPagination: PluginTrackListPaginationState
        if (initialSongs != null) {
            resolvedAlbum = cachedDetail?.album ?: album
            startSongs = if (cachedDetail != null && cachedDetail.songs.size >= initialSongs.size) {
                cachedDetail.songs
            } else {
                initialSongs.toImmutableList()
            }
            startPagination = cachedPagination ?: PluginTrackListPaginationState(songsPage = 1, songsIsEnd = true)
        } else if (cachedDetail != null && cachedDetail.songs.isNotEmpty() && cachedPagination != null) {
            resolvedAlbum = cachedDetail.album
            startSongs = cachedDetail.songs
            startPagination = cachedPagination
        } else {
            val firstPage = runCatchingCancellable {
                registry.getAlbumDetail(album.serverId, album, page = 1).getOrThrow()
            }.getOrNull() ?: return null
            if (!isSessionCurrent()) return null
            resolvedAlbum = firstPage.album
            startSongs = firstPage.songs
            startPagination = PluginTrackListPaginationState.fromInitialAlbumDetail(firstPage)
            detailCoordinator.albumDetailCache.putDetail(
                key = key,
                detail = firstPage.toAlbumWithSongs(),
                extractSummary = AlbumWithSongs::album,
            )
            detailCoordinator.updateAlbumPaginationState(key) { startPagination }
        }

        if (!startPagination.hasMoreSongs || startSongs.size >= PLUGIN_PLAYBACK_MAX_TRACKS) {
            return AlbumWithSongs(album = resolvedAlbum, songs = startSongs)
        }

        detailCoordinator.updateAlbumPaginationState(key) {
            it.copy(isLoadingMoreSongs = true, songsLoadMoreError = null)
        }
        try {
            val expanded = collectBoundedPluginSongs(
                initialSongs = startSongs,
                initialPagination = startPagination,
                maxPages = PLUGIN_PLAYBACK_MAX_PAGES,
                maxTracks = PLUGIN_PLAYBACK_MAX_TRACKS,
                isStillCurrent = isSessionCurrent,
                fetchPage = { page ->
                    registry.getAlbumSongs(
                        serverId = album.serverId,
                        album = resolvedAlbum,
                        page = page,
                    )
                },
                onPageMerged = { merged, nextPagination ->
                    if (!isSessionCurrent()) return@collectBoundedPluginSongs
                    val updatedCount = if (nextPagination.songsIsEnd) {
                        merged.size
                    } else {
                        maxOf(resolvedAlbum.songCount, merged.size)
                    }
                    resolvedAlbum = resolvedAlbum.copy(songCount = updatedCount)
                    detailCoordinator.albumDetailCache.putDetail(
                        key = key,
                        detail = AlbumWithSongs(album = resolvedAlbum, songs = merged),
                        extractSummary = AlbumWithSongs::album,
                    )
                    val keepSpinning = nextPagination.hasMoreSongs &&
                        nextPagination.songsPage < PLUGIN_PLAYBACK_MAX_PAGES &&
                        merged.size < PLUGIN_PLAYBACK_MAX_TRACKS
                    detailCoordinator.updateAlbumPaginationState(key) {
                        nextPagination.copy(isLoadingMoreSongs = keepSpinning)
                    }
                },
            )
            return AlbumWithSongs(album = resolvedAlbum, songs = expanded.songs)
        } finally {
            if (sessionCoordinator.isSessionCurrent(epoch, album.serverId)) {
                detailCoordinator.updateAlbumPaginationState(key) {
                    if (it.isLoadingMoreSongs) it.copy(isLoadingMoreSongs = false) else it
                }
            }
        }
    }

    private suspend fun expandPluginLikedSongsForPlayback(
        serverId: ServerId,
        epoch: Long,
        isSessionCurrent: () -> Boolean,
    ): ImmutableList<Song> {
        val registry = sourceRegistry ?: return persistentListOf()
        pluginCoordinator.cancelLikedSongsJob()

        val currentState = pluginCoordinator.pluginLibraryState.value
        val startSongs: ImmutableList<Song>
        val startPagination: PluginTrackListPaginationState
        if (currentState.serverId == serverId && currentState.likedSongs.isNotEmpty() && currentState.likedSongsPage > 0) {
            startSongs = currentState.likedSongs
            startPagination = PluginTrackListPaginationState(
                songsPage = currentState.likedSongsPage,
                songsIsEnd = currentState.likedSongsEnd,
                songsNextPage = if (currentState.likedSongsEnd) null else currentState.likedSongsPage + 1,
            )
        } else {
            val firstPage = runCatchingCancellable {
                registry.getUserLikedSongs(serverId, page = 1).getOrThrow()
            }.getOrNull() ?: return persistentListOf()
            if (!isSessionCurrent()) return persistentListOf()
            val savedAt = clockMs()
            pluginCoordinator.updateState { cur ->
                if (cur.serverId == serverId) cur.mergeLikedSongsPage(firstPage, savedAtEpochMs = savedAt) else cur
            }
            snapshotStorage?.let { storage ->
                runCatchingCancellable { storage.saveUserLikedSongsSnapshot(serverId, firstPage) }
            }
            val updated = pluginCoordinator.pluginLibraryState.value
            startSongs = if (updated.serverId == serverId && updated.likedSongs.isNotEmpty()) {
                updated.likedSongs
            } else {
                firstPage.items
            }
            val reachedEnd = firstPage.isEnd || firstPage.items.isEmpty()
            startPagination = PluginTrackListPaginationState(
                songsPage = firstPage.page.coerceAtLeast(1),
                songsIsEnd = reachedEnd,
                songsNextPage = if (reachedEnd) null else firstPage.page + 1,
            )
        }

        if (!startPagination.hasMoreSongs || startSongs.size >= PLUGIN_PLAYBACK_MAX_TRACKS) {
            return startSongs
        }

        pluginCoordinator.updateState { cur ->
            if (cur.serverId == serverId) cur.copy(isLoadingLikedSongs = true) else cur
        }
        try {
            val expanded = collectBoundedPluginSongs(
                initialSongs = startSongs,
                initialPagination = startPagination,
                maxPages = PLUGIN_PLAYBACK_MAX_PAGES,
                maxTracks = PLUGIN_PLAYBACK_MAX_TRACKS,
                isStillCurrent = isSessionCurrent,
                fetchPage = { page ->
                    val res = registry.getUserLikedSongs(serverId, page = page)
                    res.onSuccess { pageResult ->
                        if (isSessionCurrent()) {
                            pluginCoordinator.updateState { cur ->
                                if (cur.serverId == serverId) cur.mergeLikedSongsPage(pageResult) else cur
                            }
                        }
                    }
                    res
                },
            )
            return expanded.songs
        } finally {
            if (sessionCoordinator.isSessionCurrent(epoch, serverId)) {
                pluginCoordinator.updateState { cur ->
                    if (cur.serverId == serverId && cur.isLoadingLikedSongs) {
                        cur.copy(isLoadingLikedSongs = false)
                    } else {
                        cur
                    }
                }
            }
        }
    }

    fun playSongs(
        songs: List<Song>,
        startIndex: Int = 0,
        sourceContext: QueueSourceContext? = null,
        shuffle: Boolean = false,
    ) {
        if (songs.isEmpty()) return
        playIntentCoordinator.commitDirectReplace {
            commitPlaySongs(
                songs = songs,
                startIndex = startIndex,
                sourceContext = sourceContext,
                shuffle = shuffle,
            )
        }
    }

    fun commitPlaySongs(
        songs: List<Song>,
        startIndex: Int = 0,
        sourceContext: QueueSourceContext? = null,
        shuffle: Boolean = false,
    ) {
        playbackController.playSongs(
            songs = songs,
            startIndex = startIndex,
            sourceContext = sourceContext,
            shuffle = shuffle,
        )
    }

    /**
     * Starts an Artist Radio mix for [artist] by requesting OpenSubsonic `getSimilarSongs2`,
     * falling back to `getTopSongs` and then Room-cached songs by [artist], with Toast feedback.
     */
    fun playArtistRadio(
        artist: Artist,
        toastController: WeiloToastController? = AppToastBridge.current,
    ) {
        val serverId = artist.serverId
        val epoch = sessionCoordinator.currentEpoch()
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, serverId) }
        playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = isSessionCurrent,
            fetch = {
                val client = subsonicApiClient
                val canCallSubsonic = client != null &&
                    serverId.isSubsonicServerId &&
                    !isOfflineMode()
                var resolved: List<Song> = emptyList()
                if (canCallSubsonic) {
                    resolved = runCatchingCancellable {
                        client.getSimilarSongs2(
                            serverId = serverId,
                            songId = artist.id,
                            count = ARTIST_RADIO_TRACK_COUNT,
                        )
                    }.getOrDefault(persistentListOf())
                    if (resolved.isEmpty() && isSessionCurrent() && artist.name.isNotBlank()) {
                        resolved = runCatchingCancellable {
                            client.getTopSongs(
                                serverId = serverId,
                                artistName = artist.name,
                                count = ARTIST_RADIO_TRACK_COUNT,
                            )
                        }.getOrDefault(persistentListOf())
                    }
                }
                if (resolved.isEmpty() && isSessionCurrent()) {
                    resolved = runCatchingCancellable {
                        libraryRepository.getCachedSongsByArtist(serverId, artist.id)
                    }.getOrDefault(persistentListOf())
                        .shuffled()
                        .take(ARTIST_RADIO_TRACK_COUNT)
                }
                if (resolved.isEmpty() && isSessionCurrent()) {
                    val artistAlbums = runCatchingCancellable {
                        libraryRepository.getArtistDetail(serverId, artist.id)?.albums.orEmpty()
                    }.getOrDefault(emptyList())
                    if (artistAlbums.isNotEmpty()) {
                        resolved = runCatchingCancellable {
                            libraryRepository.getCachedSongsByAlbumIds(serverId, artistAlbums.map { it.id })
                                .values
                                .flatten()
                                .distinctBy { it.id }
                        }.getOrDefault(emptyList())
                            .shuffled()
                            .take(ARTIST_RADIO_TRACK_COUNT)
                    }
                }
                resolved
            },
            onCommit = { songs ->
                val activeToast = toastController ?: AppToastBridge.current
                if (songs.isEmpty()) {
                    activeToast?.showInfo(
                        getString(R.string.home_artist_radio_empty_toast, arrayOf(artist.name)),
                    )
                } else {
                    commitPlaySongs(
                        songs = songs,
                        startIndex = 0,
                        sourceContext = QueueSourceContext(
                            title = getString(R.string.home_artist_radio_queue_title, arrayOf(artist.name)),
                            type = QueueSourceType.ARTIST,
                            sourceId = "artist-radio:${artist.id}",
                        ),
                        shuffle = false,
                    )
                    activeToast?.showSuccess(
                        getString(R.string.home_artist_radio_started_toast, arrayOf(artist.name)),
                    )
                }
            },
        )
    }

    fun playDailyRecommendations(
        isCurrent: () -> Boolean,
        sourceId: String,
        sourceTitle: String,
        shuffle: Boolean,
        songId: String?,
        fetch: suspend () -> List<Song>,
        onUnavailable: () -> Unit,
    ) {
        if (!isCurrent()) return
        val epoch = sessionCoordinator.currentEpoch()
        val serverId = sessionCoordinator.currentServerId() ?: return
        val stillCurrent = { isCurrent() && sessionCoordinator.isSessionCurrent(epoch, serverId) }
        playIntentCoordinator.launchGuardedReplaceFetch(
            isSessionCurrent = stillCurrent,
            fetch = {
                try {
                    fetch()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
            },
            onCommit = { songs, guard ->
                val start = songId?.let { id -> songs.indexOfFirst { it.id == id } } ?: 0
                if (songs.isEmpty() || start < 0 || songs.any { it.serverId != serverId }) {
                    onUnavailable()
                } else {
                    playbackController.playSongsIfCurrent(
                        songs = songs,
                        startIndex = start,
                        sourceContext = QueueSourceContext(
                            title = sourceTitle,
                            type = QueueSourceType.DAILY_RECOMMENDATIONS,
                            sourceId = sourceId,
                        ),
                        shuffle = shuffle,
                        isCurrent = guard,
                    )
                }
            },
        )
    }

    fun enqueueDailyRecommendation(
        isCurrent: () -> Boolean,
        serverId: ServerId,
        next: Boolean,
        fetch: suspend () -> Song?,
        onUnavailable: () -> Unit,
    ) {
        if (!isCurrent()) return
        val epoch = sessionCoordinator.currentEpoch()
        val stillCurrent = { isCurrent() && sessionCoordinator.isSessionCurrent(epoch, serverId) }
        val queueMatches = {
            val state = playbackController.playbackState.value
            (state.currentSong?.serverId?.let { it == serverId } ?: true) &&
                state.queueSnapshot.items.all { it.song.serverId == serverId }
        }
        playIntentCoordinator.launchAdditiveFetch(
            isSessionCurrent = stillCurrent,
            fetch = {
                try {
                    fetch()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            },
            onCommit = { song ->
                if (song?.serverId != serverId || !queueMatches()) {
                    onUnavailable()
                } else {
                    playbackController.enqueueSongIfCurrent(song, next) { stillCurrent() && queueMatches() }
                    if (next) recordPlayNextIntent(listOf(song))
                }
            },
        )
    }

    private fun commitPlayAlbum(
        album: Album,
        songs: List<Song>,
        startIndex: Int,
        shuffle: Boolean,
    ) {
        recordRecentlyPlayedAlbum(album)
        playbackController.playAlbum(
            album = album,
            songs = songs,
            startIndex = startIndex,
            shuffle = shuffle,
        )
    }

    private fun commitPlayPlaylist(
        playlist: Playlist,
        songs: List<Song>,
        startIndex: Int,
        shuffle: Boolean,
    ) {
        recordRecentlyPlayedPlaylist(playlist)
        playbackController.playSongs(
            songs = songs,
            startIndex = startIndex,
            sourceContext = QueueSourceContext(
                title = playlist.name,
                type = QueueSourceType.PLAYLIST,
                sourceId = playlist.id,
            ),
            shuffle = shuffle,
        )
    }

    private fun recordRecentlyPlayedAlbum(album: Album) {
        val shelfItem = HomeShelfItem.Album(album = album)
        if (album.serverId.isPluginId) {
            pluginCoordinator.updateState { state ->
                if (state.serverId == album.serverId) state.withRecentlyPlayedItem(shelfItem) else state
            }
            val storage = snapshotStorage ?: return
            scope.launch {
                runCatchingCancellable {
                    storage.recordRecentlyPlayedItem(album.serverId, PluginShelfItem.AlbumItem(album = album))
                }
            }
        } else {
            recordNonPluginRecentlyPlayedItem(album.serverId, shelfItem)
        }
    }

    private fun recordRecentlyPlayedPlaylist(playlist: Playlist) {
        val shelfItem = HomeShelfItem.Playlist(playlist = playlist, eyebrow = "")
        if (playlist.serverId.isPluginId) {
            pluginCoordinator.updateState { state ->
                if (state.serverId == playlist.serverId) state.withRecentlyPlayedItem(shelfItem) else state
            }
            val storage = snapshotStorage ?: return
            scope.launch {
                runCatchingCancellable {
                    storage.recordRecentlyPlayedItem(
                        playlist.serverId,
                        PluginShelfItem.PlaylistItem(playlist = playlist),
                    )
                }
            }
        } else {
            recordNonPluginRecentlyPlayedItem(playlist.serverId, shelfItem)
        }
    }

    private fun recordRecentlyPlayedPodcast(podcast: Podcast) {
        val serverId = podcast.serverId ?: activeServer.value?.id ?: return
        val normalized = if (podcast.serverId == null) podcast.copy(serverId = serverId) else podcast
        val shelfItem = HomeShelfItem.Podcast(podcast = normalized, serverId = serverId, eyebrow = "")
        if (serverId.isPluginId) {
            pluginCoordinator.updateState { state ->
                if (state.serverId == serverId) state.withRecentlyPlayedItem(shelfItem) else state
            }
            val storage = snapshotStorage ?: return
            scope.launch {
                runCatchingCancellable {
                    storage.recordRecentlyPlayedPodcast(serverId, normalized)
                }
            }
        } else {
            recordNonPluginRecentlyPlayedItem(serverId, shelfItem)
        }
    }

    fun playPodcastEpisodes(
        podcast: Podcast,
        episodes: List<Song>,
        startIndex: Int = 0,
    ) {
        if (episodes.isEmpty()) return
        val clampedIndex = startIndex.coerceIn(0, episodes.lastIndex)
        val targetEpisode = episodes[clampedIndex]
        val resumeMs = resolveEpisodeResumePositionMs(
            episode = targetEpisode,
            resumeMap = pluginCoordinator.pluginLibraryState.value.episodeResumeMap,
        )
        val resolvedServer = podcast.serverId ?: targetEpisode.serverId
        val normalizedPodcast = if (podcast.serverId == null) podcast.copy(serverId = resolvedServer) else podcast
        playIntentCoordinator.commitDirectReplace {
            recordRecentlyPlayedPodcast(normalizedPodcast)
            playbackController.playPodcastEpisodes(
                podcast = normalizedPodcast,
                episodes = episodes,
                startIndex = clampedIndex,
                initialPositionMs = resumeMs,
            )
        }
    }

    fun playPodcastEpisode(
        episode: Song,
        fallbackPodcast: Podcast? = null,
    ) {
        val resumeMs = resolveEpisodeResumePositionMs(
            episode = episode,
            resumeMap = pluginCoordinator.pluginLibraryState.value.episodeResumeMap,
        )
        val meta = episode.podcastEpisodeMeta
        val derivedPodcast = fallbackPodcast ?: meta?.podcastId?.takeIf { it.isNotBlank() }?.let { pid ->
            Podcast(
                id = pid,
                title = meta.podcastTitle.ifBlank { episode.albumTitle ?: episode.title },
                host = episode.displayArtist,
                coverArt = episode.coverArtId,
                serverId = episode.serverId,
            )
        }
        playIntentCoordinator.commitDirectReplace {
            if (derivedPodcast != null) {
                recordRecentlyPlayedPodcast(derivedPodcast)
                playbackController.playPodcastEpisodes(
                    podcast = derivedPodcast,
                    episodes = listOf(episode),
                    startIndex = 0,
                    initialPositionMs = resumeMs,
                )
            } else {
                playbackController.playSongsAtPosition(
                    songs = listOf(episode),
                    startIndex = 0,
                    sourceContext = QueueSourceContext(
                        title = episode.albumTitle?.takeIf { it.isNotBlank() } ?: episode.title,
                        type = QueueSourceType.PODCAST,
                        sourceId = episode.id,
                    ),
                    shuffle = false,
                    initialPositionMs = resumeMs,
                )
            }
        }
    }

    fun playPodcastLatestByFetch(podcast: Podcast) {
        val serverId = podcast.serverId ?: activeServer.value?.id ?: return
        val normalized = if (podcast.serverId == null) podcast.copy(serverId = serverId) else podcast
        val key = DetailRouteKey(serverId = serverId, entityId = normalized.id)
        val cached = detailCoordinator.podcastDetailCache.snapshot(key, PluginPodcastDetail::podcast).detail
        val cachedSortOrder = detailCoordinator.podcastSortOrderSnapshot(key)
        val cachedPagination = detailCoordinator.podcastPaginationSnapshot(key)
        if (cached != null && cached.episodes.isNotEmpty()) {
            if (cachedSortOrder == PodcastEpisodeSortOrder.NEWEST_FIRST) {
                playPodcastEpisodes(cached.podcast, cached.episodes, startIndex = 0)
                return
            }
            if (cachedPagination != null && !cachedPagination.hasMoreSongs) {
                playPodcastEpisodes(
                    cached.podcast,
                    cached.episodes,
                    startIndex = cached.episodes.lastIndex,
                )
                return
            }
        }
        val registry = sourceRegistry ?: return
        val epoch = sessionCoordinator.currentEpoch()
        playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, serverId) },
            fetch = {
                registry.getPodcastDetail(
                    serverId = serverId,
                    podcast = normalized,
                    page = 1,
                    sortOrder = PodcastEpisodeSortOrder.NEWEST_FIRST,
                ).getOrNull()
            },
            onCommit = { detail ->
                if (detail != null && detail.episodes.isNotEmpty()) {
                    if (detailCoordinator.podcastSortOrderSnapshot(key) == PodcastEpisodeSortOrder.NEWEST_FIRST) {
                        detailCoordinator.podcastDetailCache.putDetail(key, detail, PluginPodcastDetail::podcast)
                        detailCoordinator.updatePodcastPaginationState(key) {
                            PluginTrackListPaginationState.fromInitialPodcastDetail(detail)
                        }
                    }
                    recordRecentlyPlayedPodcast(detail.podcast)
                    val first = detail.episodes.first()
                    val resumeMs = resolveEpisodeResumePositionMs(
                        first,
                        pluginCoordinator.pluginLibraryState.value.episodeResumeMap,
                    )
                    playbackController.playPodcastEpisodes(
                        podcast = detail.podcast,
                        episodes = detail.episodes,
                        startIndex = 0,
                        initialPositionMs = resumeMs,
                    )
                } else {
                    emitMutationNotice(
                        PluginMutationNotice(getString(R.string.bm_podcast_load_failed, emptyArray()), isError = true),
                    )
                }
            },
        )
    }

    private fun recordNonPluginRecentlyPlayedItem(
        serverId: ServerId,
        shelfItem: HomeShelfItem,
    ) {
        val existing = recentPlayedItemsByServer[serverId].orEmpty()
        val updated = (listOf(shelfItem) + existing.filterNot { it.stableKey == shelfItem.stableKey })
            .take(ListenNowLoader.HOME_SECTION_PAGE_SIZE)
            .toImmutableList()
        recentPlayedItemsByServer[serverId] = updated
        if (activeServer.value?.id == serverId) {
            listenNowSections.update { current ->
                if (current.recentItems == updated) current else current.copy(recentItems = updated)
            }
        }
    }

    fun playSingleSongOnly(song: Song) {
        playIntentCoordinator.commitDirectReplace {
            playbackController.playSingleSongOnly(song)
        }
    }

    fun playNext(song: Song) {
        playbackController.playNext(song)
        recordPlayNextIntent(listOf(song))
    }

    fun playLater(song: Song) = playbackController.playLater(song)

    fun playAlbumNext(songs: List<Song>) {
        if (songs.isEmpty()) return
        playbackController.playNext(songs)
        recordPlayNextIntent(songs)
    }

    fun playAlbumLater(songs: List<Song>) {
        if (songs.isEmpty()) return
        playbackController.playLater(songs)
    }

    /**
     * Shuffles tracks aggregated across ALL albums of [artist] (using cached Room tracks first
     * and fetching missing album tracks within a bounded concurrency window inside
     * `SubsonicRequestBudget`'s 4-request ceiling). For plugin artists with loaded songs, shuffles
     * those songs directly; otherwise expands a bounded set of plugin albums.
     */
    fun shuffleArtistAlbums(
        artist: Artist,
        albums: List<Album>,
        pluginSongs: List<Song> = emptyList(),
    ) {
        val uniqueAlbums = albums.distinctBy { it.id }
        val uniquePluginSongs = pluginSongs.distinctBy { it.id }
        if (uniqueAlbums.isEmpty() && uniquePluginSongs.isEmpty()) return

        val sourceContext = QueueSourceContext(
            title = artist.name,
            type = QueueSourceType.ARTIST,
            sourceId = artist.id,
        )

        if (artist.serverId.isPluginId) {
            if (uniquePluginSongs.isNotEmpty()) {
                playSongs(
                    songs = uniquePluginSongs,
                    startIndex = 0,
                    sourceContext = sourceContext,
                    shuffle = true,
                )
                return
            }
            val epoch = sessionCoordinator.currentEpoch()
            val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, artist.serverId) }
            playIntentCoordinator.launchReplaceFetch(
                isSessionCurrent = isSessionCurrent,
                fetch = {
                    val aggregated = LinkedHashMap<String, Song>()
                    for (album in uniqueAlbums.take(ARTIST_SHUFFLE_PLUGIN_MAX_ALBUMS)) {
                        if (!isSessionCurrent() || aggregated.size >= PLUGIN_PLAYBACK_MAX_TRACKS) break
                        val expanded = runCatchingCancellable {
                            expandPluginAlbumForPlayback(
                                album = album,
                                initialSongs = null,
                                epoch = epoch,
                                isSessionCurrent = isSessionCurrent,
                            )
                        }.getOrNull()
                        expanded?.songs.orEmpty().forEach { song ->
                            if (aggregated.size < PLUGIN_PLAYBACK_MAX_TRACKS) {
                                aggregated.putIfAbsent(song.id, song)
                            }
                        }
                    }
                    aggregated.values.toList()
                },
                onCommit = { songs ->
                    if (songs.isNotEmpty()) {
                        commitPlaySongs(
                            songs = songs,
                            startIndex = 0,
                            sourceContext = sourceContext,
                            shuffle = true,
                        )
                    }
                },
            )
            return
        }

        val epoch = sessionCoordinator.currentEpoch()
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, artist.serverId) }
        playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = isSessionCurrent,
            fetch = {
                collectArtistSongsAcrossAlbums(
                    serverId = artist.serverId,
                    artistId = artist.id,
                    albums = uniqueAlbums,
                    libraryRepository = libraryRepository,
                    isSessionCurrent = isSessionCurrent,
                )
            },
            onCommit = { songs ->
                if (songs.isNotEmpty()) {
                    commitPlaySongs(
                        songs = songs,
                        startIndex = 0,
                        sourceContext = sourceContext,
                        shuffle = true,
                    )
                }
            },
        )
    }

    private fun recordPlayNextIntent(songs: List<Song>) {
        val store = dailyRecommendationStore ?: return
        val musicSongs = songs.filterNot { it.isPodcastEpisode }
        if (musicSongs.isEmpty()) return
        val targetsByServer = musicSongs.asSequence()
            .distinctBy { it.serverId to it.id }
            .take(12)
            .groupBy({ it.serverId }, { it.id })
        if (targetsByServer.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            for ((serverId, songIds) in targetsByServer) {
                try {
                    store.recordIntents(
                        serverId = serverId,
                        songIds = songIds,
                        outcome = DailyRecommendationListenEventEntity.PLAY_NEXT,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Best-effort intent capture; ignore revoked tokens or transient store failures.
                }
            }
        }
    }

    private companion object {
        const val ARTIST_SHUFFLE_PLUGIN_MAX_ALBUMS = 12
        const val ARTIST_RADIO_TRACK_COUNT = 30
    }
}

internal const val ARTIST_SHUFFLE_FETCH_CONCURRENCY: Int = 2
internal const val ARTIST_SHUFFLE_MAX_REMOTE_ALBUM_FETCHES: Int = 24

internal suspend fun collectArtistSongsAcrossAlbums(
    serverId: ServerId,
    artistId: String,
    albums: List<Album>,
    libraryRepository: LibraryRepository,
    isSessionCurrent: () -> Boolean,
    maxConcurrency: Int = ARTIST_SHUFFLE_FETCH_CONCURRENCY,
    maxRemoteAlbumFetches: Int = ARTIST_SHUFFLE_MAX_REMOTE_ALBUM_FETCHES,
    random: Random = Random.Default,
): List<Song> {
    if (!isSessionCurrent()) return emptyList()
    val uniqueAlbums = albums.distinctBy { it.id }
    val albumIds = uniqueAlbums.map { it.id }
    val cachedByAlbum = if (albumIds.isNotEmpty()) {
        runCatchingCancellable {
            libraryRepository.getCachedSongsByAlbumIds(serverId, albumIds)
        }.getOrDefault(emptyMap())
    } else {
        emptyMap()
    }
    if (!isSessionCurrent()) return emptyList()

    val missingAlbums = if (serverId.isSubsonicServerId) {
        uniqueAlbums.filter { album ->
            val cached = cachedByAlbum[album.id].orEmpty()
            cached.isEmpty() || (album.songCount > 0 && cached.size < album.songCount)
        }
    } else {
        emptyList()
    }

    val refreshedByAlbum: Map<String, List<Song>> = if (missingAlbums.isNotEmpty()) {
        val targets = if (missingAlbums.size <= maxRemoteAlbumFetches) {
            missingAlbums
        } else {
            missingAlbums.shuffled(random).take(maxRemoteAlbumFetches)
        }
        val semaphore = Semaphore(permits = maxConcurrency.coerceAtLeast(1))
        coroutineScope {
            targets.map { album ->
                async {
                    semaphore.withPermit {
                        if (!isSessionCurrent()) return@withPermit album.id to emptyList<Song>()
                        val fetched = runCatchingCancellable {
                            libraryRepository.refreshAlbumDetail(serverId, album.id).getOrNull()?.songs.orEmpty()
                        }.getOrDefault(emptyList())
                        album.id to fetched
                    }
                }
            }.awaitAll().toMap()
        }
    } else {
        emptyMap()
    }

    if (!isSessionCurrent()) return emptyList()

    val aggregated = LinkedHashMap<String, Song>()
    uniqueAlbums.forEach { album ->
        val songs = refreshedByAlbum[album.id]?.takeIf { it.isNotEmpty() }
            ?: cachedByAlbum[album.id].orEmpty()
        songs.forEach { song ->
            aggregated.putIfAbsent(song.id, song)
        }
    }

    if (aggregated.isEmpty()) {
        val artistFallback = runCatchingCancellable {
            libraryRepository.getCachedSongsByArtist(serverId, artistId)
        }.getOrDefault(persistentListOf())
        artistFallback.forEach { song ->
            aggregated.putIfAbsent(song.id, song)
        }
    }

    return aggregated.values.toList()
}
