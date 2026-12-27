package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastController
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.data.RecentlyPlayedContainerStorage
import com.amplayer.navidrome.ui.AlbumPlaybackNotice
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.AlbumQuickPlayResolution
import com.amplayer.navidrome.ui.AppToastBridge
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.LibraryPlayIntentCoordinator
import com.amplayer.navidrome.ui.ListenNowSectionsState
import com.amplayer.navidrome.ui.PlaylistQuickPlayMode
import com.amplayer.navidrome.ui.PluginMutationNotice
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.plugin.PLUGIN_PLAYBACK_MAX_TRACKS
import com.amplayer.navidrome.ui.resolveAlbumQuickPlay
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.random.Random

/**
 * Coordinates album, playlist, liked-songs, and podcast playback intents,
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
    private val clockMs: () -> Long,
    private val emitMutationNotice: (PluginMutationNotice) -> Unit,
    private val getString: (Int, Array<out Any>) -> String = { id, _ -> id.toString() },
    private val isOfflineMode: () -> Boolean = { false },
    private val containerStore: RecentlyPlayedContainerStorage? = null,
) {
    val playIntentCoordinator = LibraryPlayIntentCoordinator(scope)
    private val pluginPlaylistPlaybackExpander = PluginPlaylistPlaybackExpander(
        sessionCoordinator = sessionCoordinator, detailCoordinator = detailCoordinator,
        pluginCoordinator = pluginCoordinator, sourceRegistry = sourceRegistry,
    )
    private val pluginAlbumPlaybackExpander = PluginAlbumPlaybackExpander(
        sessionCoordinator = sessionCoordinator, detailCoordinator = detailCoordinator,
        pluginCoordinator = pluginCoordinator, sourceRegistry = sourceRegistry,
    )
    private val pluginLikedSongsPlaybackExpander = PluginLikedSongsPlaybackExpander(
        sessionCoordinator = sessionCoordinator, pluginCoordinator = pluginCoordinator,
        sourceRegistry = sourceRegistry, snapshotStorage = snapshotStorage, clockMs = clockMs,
    )
    private val continuationPlaybackExpander = PluginContinuationPlaybackExpander(
        scope = scope, playbackController = playbackController, sourceRegistry = sourceRegistry,
    )
    private val recentlyPlayedRecorder = RecentlyPlayedHistoryRecorder(
        scope = scope, activeServer = activeServer, sessionCoordinator = sessionCoordinator,
        listenNowSections = listenNowSections, pluginCoordinator = pluginCoordinator,
        snapshotStorage = snapshotStorage, containerStore = containerStore,
    )
    private val podcastPlaybackCoordinator = PodcastPlaybackCoordinator(
        activeServer = activeServer, playbackController = playbackController,
        sessionCoordinator = sessionCoordinator, playIntentCoordinator = playIntentCoordinator,
        detailCoordinator = detailCoordinator, pluginCoordinator = pluginCoordinator,
        sourceRegistry = sourceRegistry, recordRecentlyPlayedPodcast = recentlyPlayedRecorder::recordPodcast,
        emitMutationNotice = emitMutationNotice, getString = getString,
    )

    private val _albumPlaybackNotices = Channel<AlbumPlaybackNotice>(Channel.BUFFERED)
    val albumPlaybackNotices: Flow<AlbumPlaybackNotice> = _albumPlaybackNotices.receiveAsFlow()

    fun cancelForSessionSwitch() {
        continuationPlaybackExpander.cancelActive()
        playIntentCoordinator.cancelAll()
        recentlyPlayedRecorder.cancelHydration()
    }
    fun cancelAll() {
        continuationPlaybackExpander.cancelActive()
        playIntentCoordinator.cancelAll()
        recentlyPlayedRecorder.cancelAll()
    }
    fun evictRecentlyPlayedServer(serverId: ServerId) = recentlyPlayedRecorder.evictServer(serverId)

    suspend fun awaitPendingPlayFetches() {
        playIntentCoordinator.awaitPendingFetches()
        continuationPlaybackExpander.awaitPending()
    }

    fun restoreRecentPlayedItemsForServer(serverId: ServerId) =
        recentlyPlayedRecorder.restoreForServer(serverId)

    fun playAlbum(album: Album, songs: List<Song>, startIndex: Int = 0, shuffle: Boolean = false) {
        if (songs.isEmpty()) return
        continuationPlaybackExpander.cancelActive()
        val key = DetailRouteKey(serverId = album.serverId, entityId = album.id)
        val pagination = if (album.serverId.isPluginId) detailCoordinator.albumPaginationSnapshot(key) else null
        if (!album.serverId.isPluginId || sourceRegistry == null || pagination?.hasMoreSongs != true || songs.size >= PLUGIN_PLAYBACK_MAX_TRACKS) {
            playIntentCoordinator.commitDirectReplace { commitPlayAlbum(album, songs, startIndex, shuffle) }
            return
        }
        val epoch = sessionCoordinator.currentEpoch()
        val expectedAuthRevision = pluginCoordinator.pluginLibraryState.value.takeIf { it.serverId == album.serverId }?.authRevision
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, album.serverId) && isPluginAuthCurrent(album.serverId, expectedAuthRevision) }
        playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = isSessionCurrent,
            fetch = { pluginAlbumPlaybackExpander.expandForPlayback(album, songs, epoch, isSessionCurrent, expectedAuthRevision) },
            onCommit = { expanded ->
                val resolvedSongs = expanded?.songs?.takeIf { it.isNotEmpty() } ?: songs
                commitPlayAlbum(expanded?.album ?: album, resolvedSongs, startIndex.coerceIn(0, resolvedSongs.lastIndex), shuffle)
            },
        )
    }

    fun playAlbumByFetch(
        album: Album,
        mode: AlbumQuickPlayMode = AlbumQuickPlayMode.PLAY_NOW,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        val expectedAuthRevision = if (album.serverId.isPluginId) {
            pluginCoordinator.pluginLibraryState.value
                .takeIf { it.serverId == album.serverId }
                ?.authRevision
        } else {
            null
        }
        val isSessionCurrent = {
            sessionCoordinator.isSessionCurrent(epoch, album.serverId) &&
                isPluginAuthCurrent(album.serverId, expectedAuthRevision)
        }
        val fetchResolution: suspend () -> AlbumQuickPlayResolution = {
            if (album.serverId.isPluginId) {
                val refreshed = pluginAlbumPlaybackExpander.expandForPlayback(
                    album = album,
                    initialSongs = null,
                    epoch = epoch,
                    isSessionCurrent = isSessionCurrent,
                    expectedAuthRevision = expectedAuthRevision,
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
            -> {
                continuationPlaybackExpander.cancelActive()
                playIntentCoordinator.launchReplaceFetch(
                isSessionCurrent = isSessionCurrent,
                fetch = fetchResolution,
                onCommit = { resolution ->
                    if (resolution.songs.isNotEmpty()) {
                        commitPlayAlbum(album, resolution.songs, 0, mode == AlbumQuickPlayMode.SHUFFLE)
                    }
                    resolution.notice?.let { _albumPlaybackNotices.trySend(it) }
                },
            )
            }
            AlbumQuickPlayMode.PLAY_NEXT,
            AlbumQuickPlayMode.PLAY_LATER,
            -> playIntentCoordinator.launchAdditiveFetch(
                isSessionCurrent = isSessionCurrent,
                fetch = fetchResolution,
                onCommit = { resolution ->
                    if (resolution.songs.isNotEmpty()) {
                        when (mode) {
                            AlbumQuickPlayMode.PLAY_NEXT -> playAlbumNext(resolution.songs)
                            AlbumQuickPlayMode.PLAY_LATER -> playAlbumLater(resolution.songs)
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
        continuationPlaybackExpander.cancelActive()
        val key = DetailRouteKey(serverId = playlist.serverId, entityId = playlist.id)
        val isRemotePlugin = isRemotePluginPlaylist(playlist.serverId, playlist.id)
        val pagination = if (isRemotePlugin) detailCoordinator.playlistPaginationSnapshot(key) else null
        if (!isRemotePlugin || sourceRegistry == null || pagination?.hasMoreSongs != true || songs.size >= PLUGIN_PLAYBACK_MAX_TRACKS) {
            playIntentCoordinator.commitDirectReplace { commitPlayPlaylist(playlist, songs, startIndex, shuffle) }
            return
        }
        val epoch = sessionCoordinator.currentEpoch()
        val expectedAuthRevision = pluginCoordinator.pluginLibraryState.value.takeIf { it.serverId == playlist.serverId }?.authRevision
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, playlist.serverId) && isPluginAuthCurrent(playlist.serverId, expectedAuthRevision) }
        playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = isSessionCurrent,
            fetch = { pluginPlaylistPlaybackExpander.expandForPlayback(playlist, songs, epoch, isSessionCurrent, expectedAuthRevision) },
            onCommit = { expanded ->
                val resolvedSongs = expanded?.songs?.takeIf { it.isNotEmpty() } ?: songs
                commitPlayPlaylist(expanded?.playlist ?: playlist, resolvedSongs, startIndex.coerceIn(0, resolvedSongs.lastIndex), shuffle)
            },
        )
    }

    fun playPlaylistByFetch(
        playlist: Playlist,
        mode: PlaylistQuickPlayMode,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        val isRemotePlugin = isRemotePluginPlaylist(playlist.serverId, playlist.id)
        val expectedAuthRevision = if (isRemotePlugin) {
            pluginCoordinator.pluginLibraryState.value
                .takeIf { it.serverId == playlist.serverId }
                ?.authRevision
        } else {
            null
        }
        val isSessionCurrent = {
            sessionCoordinator.isSessionCurrent(epoch, playlist.serverId) &&
                isPluginAuthCurrent(playlist.serverId, expectedAuthRevision)
        }
        val fetchDetail: suspend () -> PlaylistWithSongs? = {
            if (isRemotePlugin) {
                pluginPlaylistPlaybackExpander.expandForPlayback(
                    playlist = playlist,
                    initialSongs = null,
                    epoch = epoch,
                    isSessionCurrent = isSessionCurrent,
                    expectedAuthRevision = expectedAuthRevision,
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
            -> {
                continuationPlaybackExpander.cancelActive()
                playIntentCoordinator.launchReplaceFetch(
                isSessionCurrent = isSessionCurrent,
                fetch = fetchDetail,
                onCommit = { detail ->
                    val songs = detail?.songs.orEmpty()
                    if (songs.isNotEmpty()) commitPlayPlaylist(detail?.playlist ?: playlist, songs, 0, mode == PlaylistQuickPlayMode.SHUFFLE)
                },
            )
            }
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
                            PlaylistQuickPlayMode.PLAY_LATER -> playAlbumLater(songs)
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
        continuationPlaybackExpander.cancelActive()
        val epoch = sessionCoordinator.currentEpoch()
        val expectedAuthRevision = if (serverId.isPluginId) {
            pluginCoordinator.pluginLibraryState.value.takeIf { it.serverId == serverId }?.authRevision
        } else null
        val isSessionCurrent = {
            sessionCoordinator.isSessionCurrent(epoch, serverId) &&
                isPluginAuthCurrent(serverId, expectedAuthRevision)
        }
        return playIntentCoordinator.runSuspendReplace(
            isSessionCurrent = isSessionCurrent,
            fetch = {
                if (serverId.isPluginId) {
                    val songs = pluginLikedSongsPlaybackExpander.expandForPlayback(
                        serverId, epoch, isSessionCurrent, expectedAuthRevision,
                    )
                    val cachedLiked = pluginCoordinator.pluginLibraryState.value.takeIf { it.serverId == serverId }?.likedPlaylist
                        ?: if (songs.isNotEmpty() && isSessionCurrent()) {
                            runSuspendCatching { snapshotStorage?.loadUserPlaylistsSnapshot(serverId)?.data?.likedPlaylist }.getOrNull()
                        } else null
                    songs to cachedLiked
                } else {
                    libraryRepository.observeStarred(serverId).firstOrNull()?.songs.orEmpty() to null
                }
            },
            onCommit = { (starredSongs, cachedLiked) ->
                if (starredSongs.isEmpty()) return@runSuspendReplace false
                val likedPlaylist = if (serverId.isPluginId) {
                    pluginCoordinator.pluginLibraryState.value.takeIf { it.serverId == serverId }?.likedPlaylist ?: cachedLiked
                } else null
                if (likedPlaylist != null) commitPlayPlaylist(likedPlaylist, starredSongs, startIndex = 0, shuffle = true)
                else commitPlaySongs(starredSongs, shuffle = true)
                true
            },
        )
    }

    fun playPluginLikedSongs(songs: List<Song>, startIndex: Int = 0, shuffle: Boolean = false) {
        if (songs.isEmpty()) return
        continuationPlaybackExpander.cancelActive()
        val serverId = songs.first().serverId
        val state = pluginCoordinator.pluginLibraryState.value
        val hasMore = serverId.isPluginId && sourceRegistry != null &&
            state.serverId == serverId && !state.likedSongsEnd &&
            state.likedSongsPage > 0 && songs.size < PLUGIN_PLAYBACK_MAX_TRACKS
        val commitLiked: (List<Song>, Int) -> Unit = { resolved, idx ->
            val likedPlaylist = pluginCoordinator.pluginLibraryState.value
                .takeIf { it.serverId == serverId }?.likedPlaylist ?: state.takeIf { it.serverId == serverId }?.likedPlaylist
            if (likedPlaylist != null) {
                commitPlayPlaylist(likedPlaylist, resolved, startIndex = idx, shuffle = shuffle)
            } else {
                commitPlaySongs(songs = resolved, startIndex = idx, shuffle = shuffle)
            }
        }
        if (!hasMore) {
            playIntentCoordinator.commitDirectReplace { commitLiked(songs, startIndex) }
            return
        }
        val epoch = sessionCoordinator.currentEpoch()
        val expectedAuthRevision = state.authRevision
        val isSessionCurrent = {
            sessionCoordinator.isSessionCurrent(epoch, serverId) && isPluginAuthCurrent(serverId, expectedAuthRevision)
        }
        playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = isSessionCurrent,
            fetch = {
                pluginLikedSongsPlaybackExpander.expandForPlayback(
                    serverId = serverId, epoch = epoch,
                    isSessionCurrent = isSessionCurrent, expectedAuthRevision = expectedAuthRevision,
                )
            },
            onCommit = { expandedSongs ->
                val resolved = expandedSongs.ifEmpty { songs }
                commitLiked(resolved, startIndex.coerceIn(0, resolved.lastIndex))
            },
        )
    }

    private fun isPluginAuthCurrent(serverId: ServerId, expectedAuthRevision: Long?): Boolean {
        if (expectedAuthRevision == null) return true
        val state = pluginCoordinator.pluginLibraryState.value
        return state.serverId != serverId || state.authRevision == expectedAuthRevision
    }

    fun playSongs(
        songs: List<Song>,
        startIndex: Int = 0,
        sourceContext: QueueSourceContext? = null,
        shuffle: Boolean = false,
    ) {
        if (songs.isEmpty()) return
        continuationPlaybackExpander.cancelActive()
        playIntentCoordinator.commitDirectReplace {
            commitPlaySongs(songs, startIndex, sourceContext, shuffle)
        }
    }

    /**
     * Immediately starts playing [song] and asynchronously expands any plugin-provided continuation
     * tracks (via `getPlaybackContinuation` or `expandAlbumOnSinglePlay` album fallback) into
     * `QueueSection.CONTINUATION` without interrupting playback.
     */
    fun playSongWithContinuation(song: Song, entryPoint: String = "search") {
        continuationPlaybackExpander.cancelActive()
        val previousQueueItemId = playbackController.playbackState.value.queueSnapshot.currentItem?.queueItemId
        var immediateQueueItemId: String? = null
        playIntentCoordinator.commitDirectReplace {
            commitPlaySongs(songs = listOf(song), startIndex = 0, sourceContext = null, shuffle = false)
            immediateQueueItemId = playbackController.playbackState.value.queueSnapshot.currentItem
                ?.takeIf {
                    it.song.serverId == song.serverId &&
                        it.song.id == song.id &&
                        it.queueItemId != previousQueueItemId
                }
                ?.queueItemId
        }
        val epoch = sessionCoordinator.currentEpoch()
        val expectedAuthRevision = pluginCoordinator.pluginLibraryState.value
            .takeIf { it.serverId == song.serverId }
            ?.authRevision
        val isSessionCurrent = {
            sessionCoordinator.isSessionCurrent(epoch, song.serverId) &&
                isPluginAuthCurrent(song.serverId, expectedAuthRevision)
        }
        continuationPlaybackExpander.launchIfEligible(
            song = song,
            entryPoint = entryPoint,
            previousQueueItemId = previousQueueItemId,
            immediateQueueItemId = immediateQueueItemId,
            isSessionCurrent = isSessionCurrent,
            isOfflineMode = isOfflineMode,
        )
    }

    fun commitPlaySongs(
        songs: List<Song>,
        startIndex: Int = 0,
        sourceContext: QueueSourceContext? = null,
        shuffle: Boolean = false,
    ) {
        playbackController.playSongs(songs, startIndex, sourceContext, shuffle)
    }

    /**
     * Starts an Artist Radio mix for [artist] using source radio/top-song capabilities when online,
     * falling back to Room-cached songs by [artist], with Toast feedback.
     */
    fun playArtistRadio(
        artist: Artist,
        toastController: WeiloToastController? = AppToastBridge.current,
    ) {
        continuationPlaybackExpander.cancelActive()
        val serverId = artist.serverId
        val epoch = sessionCoordinator.currentEpoch()
        val isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, serverId) }
        playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = isSessionCurrent,
            fetch = {
                val registry = sourceRegistry?.takeIf { !isOfflineMode() && it.getSource(serverId) != null }
                val caps = registry?.capabilitiesFor(serverId)
                var resolved: List<Song> = emptyList()
                if (registry != null && caps?.supportsSimilarSongs == true) {
                    val seedSong = runSuspendCatching {
                        libraryRepository.getTopSongsByArtist(serverId, artist.id, limit = 1).firstOrNull()
                            ?: libraryRepository.getCachedSongsByArtist(serverId, artist.id).firstOrNull()
                    }.getOrNull()
                    if (seedSong != null) {
                        resolved = runSuspendCatching {
                            registry.getSimilarSongs(serverId, seedSong, ARTIST_RADIO_TRACK_COUNT).getOrNull().orEmpty()
                        }.getOrDefault(emptyList())
                    }
                }
                if (resolved.isEmpty() && isSessionCurrent() && registry != null && caps?.supportsArtistInfo == true) {
                    resolved = runSuspendCatching {
                        registry.getArtistInfo(serverId, artist).getOrNull()?.topSongs.orEmpty()
                    }.getOrDefault(emptyList()).take(ARTIST_RADIO_TRACK_COUNT)
                }
                if (resolved.isEmpty() && isSessionCurrent()) {
                    resolved = runSuspendCatching {
                        libraryRepository.getCachedSongsByArtist(serverId, artist.id)
                    }.getOrDefault(persistentListOf())
                        .shuffled()
                        .take(ARTIST_RADIO_TRACK_COUNT)
                }
                if (resolved.isEmpty() && isSessionCurrent()) {
                    val artistAlbums = runSuspendCatching {
                        libraryRepository.getArtistDetail(serverId, artist.id)?.albums.orEmpty()
                    }.getOrDefault(emptyList())
                    if (artistAlbums.isNotEmpty()) {
                        resolved = runSuspendCatching {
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

    private fun commitPlayAlbum(
        album: Album,
        songs: List<Song>,
        startIndex: Int,
        shuffle: Boolean,
    ) {
        recentlyPlayedRecorder.recordAlbum(album)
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
        recentlyPlayedRecorder.recordPlaylist(playlist)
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

    fun playPodcastEpisodes(podcast: Podcast, episodes: List<Song>, startIndex: Int = 0) {
        continuationPlaybackExpander.cancelActive()
        podcastPlaybackCoordinator.playPodcastEpisodes(podcast, episodes, startIndex)
    }

    fun playPodcastEpisode(episode: Song, fallbackPodcast: Podcast? = null) {
        continuationPlaybackExpander.cancelActive()
        podcastPlaybackCoordinator.playPodcastEpisode(episode, fallbackPodcast)
    }

    fun playPodcastLatestByFetch(podcast: Podcast) {
        continuationPlaybackExpander.cancelActive()
        podcastPlaybackCoordinator.playPodcastLatestByFetch(podcast)
    }

    fun playSingleSongOnly(song: Song) {
        continuationPlaybackExpander.cancelActive()
        playIntentCoordinator.commitDirectReplace { playbackController.playSingleSongOnly(song) }
    }

    fun playNext(song: Song) {
        playbackController.playNext(song)
    }

    fun playLater(song: Song) = playbackController.playLater(song)

    fun playAlbumNext(songs: List<Song>) {
        if (songs.isEmpty()) return
        playbackController.playNext(songs)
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
        continuationPlaybackExpander.cancelActive()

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
                        val expanded = runSuspendCatching {
                            pluginAlbumPlaybackExpander.expandForPlayback(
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
        runSuspendCatching {
            libraryRepository.getCachedSongsByAlbumIds(serverId, albumIds)
        }.getOrDefault(emptyMap())
    } else {
        emptyMap()
    }
    if (!isSessionCurrent()) return emptyList()

    val missingAlbums = if (!serverId.isLocalFolderId && !serverId.isPluginId) {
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
                        val fetched = runSuspendCatching {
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
        val artistFallback = runSuspendCatching {
            libraryRepository.getCachedSongsByArtist(serverId, artistId)
        }.getOrDefault(persistentListOf())
        artistFallback.forEach { song ->
            aggregated.putIfAbsent(song.id, song)
        }
    }

    return aggregated.values.toList()
}
