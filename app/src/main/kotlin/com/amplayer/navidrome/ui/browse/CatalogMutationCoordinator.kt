package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.ui.DetailRefreshEngine
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.PluginMutationNotice
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.plugin.isPluginAuthFailure
import com.amplayer.navidrome.ui.plugin.isPluginSetupFailure
import com.amplayer.navidrome.ui.plugin.movePlaylistTrack
import com.amplayer.navidrome.util.runCatchingCancellable
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * Coordinates optimistic favorite/save/follow/subscribe/playlist CRUD mutations across Subsonic,
 * Local Folder, and Plugin sources, with write-through SWR disk snapshot updates on `plugin:*`
 * so navigating back or cold-rehydrating never resurrects stale items.
 */
internal class CatalogMutationCoordinator(
    private val scope: CoroutineScope,
    private val activeServer: StateFlow<ServerConfig?>,
    private val playbackState: StateFlow<PlaybackUiState>,
    private val nowPlayingPlaybackState: StateFlow<PlaybackUiState>,
    private val playbackController: PlaybackController,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val sourceRegistry: SourceRegistry?,
    private val detailCoordinator: DetailRouteCoordinator,
    private val pluginCoordinator: PluginLibraryCoordinator,
    private val getString: (Int, Array<out Any>) -> String = { id, _ -> id.toString() },
    private val libraryRepository: LibraryRepository? = null,
    private val subsonicApiClient: SubsonicApiClient? = null,
    private val pluginRatingCapabilityProvider: ((ServerId) -> Boolean)? = null,
    private val pluginRatingHandler: (suspend (Song, Int) -> Result<Boolean>)? = null,
) {
    private val _pluginMutationNotices = Channel<PluginMutationNotice>(Channel.BUFFERED)
    val pluginMutationNotices: Flow<PluginMutationNotice> = _pluginMutationNotices.receiveAsFlow()

    private fun str(resId: Int, vararg args: Any): String = getString(resId, args)

    fun emitNotice(notice: PluginMutationNotice) {
        _pluginMutationNotices.trySend(notice)
    }

    fun emitUnsupportedRatingNotice() {
        _pluginMutationNotices.trySend(PluginMutationNotice(str(R.string.song_rating_unsupported_toast)))
    }

    fun canRateSong(song: Song): Boolean {
        if (song.isPodcastEpisode) return false
        return when {
            song.serverId.isSubsonicServerId -> true
            song.serverId.isLocalFolderId -> true
            song.serverId.isPluginId -> pluginRatingCapabilityProvider?.invoke(song.serverId) == true
            else -> false
        }
    }

    fun setSongRating(song: Song, rating: Int) {
        if (!canRateSong(song)) {
            emitUnsupportedRatingNotice()
            return
        }
        val targetRating = rating.coerceIn(0, 5)
        val normalizedRating = targetRating.takeIf { it in 1..5 }
        val previousRating = song.userRating

        if (song.serverId.isSubsonicServerId && playbackState.value.offlineMode) {
            _pluginMutationNotices.trySend(
                PluginMutationNotice(
                    message = str(R.string.song_rating_offline_toast),
                    isError = true,
                ),
            )
            return
        }

        if (song.serverId.isPluginId) {
            val snapshot = pluginCoordinator.pluginLibraryState.value
            if (snapshot.serverId == song.serverId && snapshot.supportsUserAuth && !snapshot.isLoggedIn) {
                _pluginMutationNotices.trySend(
                    PluginMutationNotice(
                        message = str(R.string.bm_mutation_login_required),
                        isError = true,
                        requiresAuth = true,
                    ),
                )
                return
            }
            val handler = pluginRatingHandler
            if (handler == null) {
                emitUnsupportedRatingNotice()
                return
            }
            val epoch = sessionCoordinator.currentEpoch()
            applyLocalSongRatingOptimistic(song, normalizedRating)
            scope.launch {
                val result = runCatchingCancellable { handler(song, targetRating).getOrThrow() }
                val succeeded = result.getOrNull() == true
                if (succeeded) {
                    if (sessionCoordinator.isSessionCurrent(epoch, song.serverId)) {
                        emitRatingSavedNotice(targetRating)
                    }
                } else {
                    applyLocalSongRatingOptimistic(song, previousRating)
                    if (sessionCoordinator.isSessionCurrent(epoch, song.serverId)) {
                        val err = result.exceptionOrNull()
                        if (err != null) {
                            emitPluginMutationFailure(err, fallback = str(R.string.song_rating_failed_toast))
                        } else {
                            _pluginMutationNotices.trySend(
                                PluginMutationNotice(str(R.string.song_rating_failed_toast), isError = true),
                            )
                        }
                    }
                }
            }
            return
        }

        val epoch = sessionCoordinator.currentEpoch()
        applyLocalSongRatingOptimistic(song, normalizedRating)

        if (song.serverId.isLocalFolderId) {
            scope.launch {
                val persistResult = runCatchingCancellable {
                    libraryRepository?.setSongRating(song.serverId, song.id, normalizedRating)
                }
                if (persistResult.isSuccess) {
                    if (sessionCoordinator.isSessionCurrent(epoch, song.serverId)) {
                        emitRatingSavedNotice(targetRating)
                    }
                } else {
                    applyLocalSongRatingOptimistic(song, previousRating)
                    if (sessionCoordinator.isSessionCurrent(epoch, song.serverId)) {
                        _pluginMutationNotices.trySend(
                            PluginMutationNotice(str(R.string.song_rating_failed_toast), isError = true),
                        )
                    }
                }
            }
            return
        }

        // Subsonic server: optimistic Room + playback update, sync via /rest/setRating, rollback on failure.
        scope.launch {
            runCatchingCancellable {
                libraryRepository?.setSongRating(song.serverId, song.id, normalizedRating)
            }
            val serverResult = runCatchingCancellable {
                val api = subsonicApiClient ?: error("SubsonicApiClient unavailable")
                api.setRating(song.serverId, song.id, targetRating)
            }
            if (serverResult.isSuccess) {
                if (sessionCoordinator.isSessionCurrent(epoch, song.serverId)) {
                    emitRatingSavedNotice(targetRating)
                }
            } else {
                runCatchingCancellable {
                    libraryRepository?.setSongRating(song.serverId, song.id, previousRating)
                }
                applyLocalSongRatingOptimistic(song, previousRating)
                if (sessionCoordinator.isSessionCurrent(epoch, song.serverId)) {
                    _pluginMutationNotices.trySend(
                        PluginMutationNotice(str(R.string.song_rating_failed_toast), isError = true),
                    )
                }
            }
        }
    }

    private fun applyLocalSongRatingOptimistic(song: Song, rating: Int?) {
        playbackController.updateSongRating(
            serverId = song.serverId,
            songId = song.id,
            rating = rating,
        )
        val albumId = song.albumId?.takeIf { it.isNotBlank() } ?: return
        val key = DetailRouteKey(serverId = song.serverId, entityId = albumId)
        synchronized(detailCoordinator.commitLock) {
            detailCoordinator.albumDetailCache.updateDetailIfPresent(key) { detail ->
                if (detail.songs.none { it.id == song.id }) {
                    detail
                } else {
                    detail.copy(
                        songs = detail.songs.map { item ->
                            if (item.id == song.id) item.copy(userRating = rating) else item
                        }.toImmutableList(),
                    )
                }
            }
        }
    }

    private fun emitRatingSavedNotice(targetRating: Int) {
        val message = if (targetRating in 1..5) {
            str(R.string.song_rating_saved_toast, targetRating)
        } else {
            str(R.string.song_rating_cleared_toast)
        }
        _pluginMutationNotices.trySend(PluginMutationNotice(message))
    }

    fun toggleFavoriteCurrent() {
        val current = nowPlayingPlaybackState.value.currentSong ?: playbackState.value.currentSong
        if (current != null && current.serverId.isPluginId) {
            toggleFavorite(current)
        } else {
            playbackController.toggleFavoriteCurrent()
        }
    }

    fun toggleFavorite(song: Song) {
        if (!song.serverId.isPluginId) {
            playbackController.toggleFavorite(song)
            return
        }
        val source = sourceRegistry?.getSource(song.serverId)
        val caps = source?.capabilities ?: pluginCoordinator.pluginLibraryState.value.capabilities
        if (source == null || !caps.supportsSongLikeMutation) {
            _pluginMutationNotices.trySend(PluginMutationNotice(str(R.string.bm_mutation_song_like_unsupported)))
            return
        }
        val snapshot = pluginCoordinator.pluginLibraryState.value
        if (snapshot.serverId == song.serverId && snapshot.supportsUserAuth && !snapshot.isLoggedIn) {
            _pluginMutationNotices.trySend(PluginMutationNotice(str(R.string.bm_mutation_login_required), isError = true, requiresAuth = true))
            return
        }
        val currentlyLiked = if (snapshot.serverId == song.serverId &&
            (snapshot.hasLoadedLikedSongIds || snapshot.likedSongsPage > 0)
        ) {
            song.id in snapshot.likedSongIds
        } else {
            song.isStarred || (snapshot.serverId == song.serverId && song.id in snapshot.likedSongIds)
        }
        val nextLiked = !currentlyLiked
        val epoch = sessionCoordinator.currentEpoch()
        pluginCoordinator.updateState { state ->
            if (state.serverId == song.serverId) state.withSongLikedOptimistic(song, nextLiked) else state
        }
        scope.launch {
            val result = runCatchingCancellable {
                source.setSongLiked(song, nextLiked).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, song.serverId)) return@launch
            result.onSuccess { confirmedLiked ->
                if (confirmedLiked != nextLiked) {
                    pluginCoordinator.updateState { state ->
                        if (state.serverId == song.serverId) state.withSongLikedOptimistic(song, confirmedLiked) else state
                    }
                }
                pluginCoordinator.persistLikedSongsMutation(song.serverId, song, confirmedLiked)
            }.onFailure { err ->
                pluginCoordinator.updateState { state ->
                    if (state.serverId == song.serverId) state.withSongLikedOptimistic(song, currentlyLiked) else state
                }
                emitPluginMutationFailure(err, fallback = str(R.string.bm_mutation_song_like_failed))
            }
        }
    }

    fun toggleFavoriteAlbum(album: Album) {
        if (!album.serverId.isPluginId) {
            val nextStarred = !album.isStarred
            val key = DetailRouteKey(serverId = album.serverId, entityId = album.id)
            synchronized(detailCoordinator.commitLock) {
                detailCoordinator.albumStarOverlay.recordToggle(key, nextStarred)
                detailCoordinator.albumDetailCache.updateSummaryIfPresent(key) { current ->
                    current.copy(isStarred = nextStarred)
                }
                detailCoordinator.albumDetailCache.updateDetailIfPresent(key) { current ->
                    current.copy(album = current.album.copy(isStarred = nextStarred))
                }
            }
            playbackController.toggleFavoriteAlbum(album)
            return
        }

        val source = sourceRegistry?.getSource(album.serverId)
        val caps = source?.capabilities ?: pluginCoordinator.pluginLibraryState.value.capabilities
        if (source == null || !caps.supportsCollectionSaveMutation) {
            _pluginMutationNotices.trySend(PluginMutationNotice(str(R.string.bm_mutation_album_like_unsupported)))
            return
        }
        val snapshot = pluginCoordinator.pluginLibraryState.value
        if (snapshot.serverId == album.serverId && snapshot.supportsUserAuth && !snapshot.isLoggedIn) {
            _pluginMutationNotices.trySend(PluginMutationNotice(str(R.string.bm_mutation_login_required), isError = true, requiresAuth = true))
            return
        }
        val key = DetailRouteKey(serverId = album.serverId, entityId = album.id)
        val currentlySaved = album.isStarred ||
            (snapshot.serverId == album.serverId && snapshot.isAlbumSaved(album.id))
        val nextSaved = !currentlySaved
        val epoch = sessionCoordinator.currentEpoch()

        detailCoordinator.savedCheckCache.invalidate(album.serverId, PluginCollectionType.ALBUM, album.id)
        applyPluginAlbumStarOptimistic(key, album, nextSaved)
        scope.launch {
            val result = runCatchingCancellable {
                source.setCollectionSaved(PluginCollectionType.ALBUM, album.id, nextSaved).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, album.serverId)) return@launch
            result.onSuccess { confirmedSaved ->
                if (confirmedSaved != nextSaved) {
                    applyPluginAlbumStarOptimistic(key, album, confirmedSaved)
                }
                pluginCoordinator.persistSavedAlbumsMutation(album.serverId, album, confirmedSaved)
            }.onFailure { err ->
                applyPluginAlbumStarOptimistic(key, album, currentlySaved)
                emitPluginMutationFailure(err, fallback = str(R.string.bm_mutation_album_like_failed))
            }
        }
    }

    private fun applyPluginAlbumStarOptimistic(key: DetailRouteKey, album: Album, saved: Boolean) {
        synchronized(detailCoordinator.commitLock) {
            detailCoordinator.albumStarOverlay.recordToggle(key, saved)
            detailCoordinator.albumDetailCache.updateSummaryIfPresent(key) { current ->
                current.copy(isStarred = saved)
            }
            detailCoordinator.albumDetailCache.updateDetailIfPresent(key) { current ->
                current.copy(album = current.album.copy(isStarred = saved))
            }
        }
        pluginCoordinator.updateState { state ->
            if (state.serverId == album.serverId) state.withAlbumSavedOptimistic(album, saved) else state
        }
    }

    fun toggleFavoriteArtist(artist: Artist) {
        if (!artist.serverId.isPluginId) {
            val nextStarred = !artist.isStarred
            val key = DetailRouteKey(serverId = artist.serverId, entityId = artist.id)
            synchronized(detailCoordinator.commitLock) {
                detailCoordinator.artistStarOverlay.recordToggle(key, nextStarred)
                detailCoordinator.artistDetailCache.updateSummaryIfPresent(key) { current ->
                    current.copy(isStarred = nextStarred)
                }
                detailCoordinator.artistDetailCache.updateDetailIfPresent(key) { current ->
                    current.copy(artist = current.artist.copy(isStarred = nextStarred))
                }
            }
            playbackController.toggleFavoriteArtist(artist)
            return
        }

        val source = sourceRegistry?.getSource(artist.serverId)
        val caps = source?.capabilities ?: pluginCoordinator.pluginLibraryState.value.capabilities
        if (source == null || !caps.supportsCollectionSaveMutation) {
            _pluginMutationNotices.trySend(PluginMutationNotice(str(R.string.bm_mutation_artist_follow_unsupported)))
            return
        }
        val snapshot = pluginCoordinator.pluginLibraryState.value
        if (snapshot.serverId == artist.serverId && snapshot.supportsUserAuth && !snapshot.isLoggedIn) {
            _pluginMutationNotices.trySend(PluginMutationNotice(str(R.string.bm_mutation_login_required), isError = true, requiresAuth = true))
            return
        }
        val key = DetailRouteKey(serverId = artist.serverId, entityId = artist.id)
        val currentlyFollowed = artist.isStarred ||
            (snapshot.serverId == artist.serverId && snapshot.isArtistFollowed(artist.id))
        val nextFollowed = !currentlyFollowed
        val epoch = sessionCoordinator.currentEpoch()

        detailCoordinator.savedCheckCache.invalidate(artist.serverId, PluginCollectionType.ARTIST, artist.id)
        applyPluginArtistStarOptimistic(key, artist, nextFollowed)
        scope.launch {
            val result = runCatchingCancellable {
                source.setCollectionSaved(PluginCollectionType.ARTIST, artist.id, nextFollowed).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, artist.serverId)) return@launch
            result.onSuccess { confirmedFollowed ->
                if (confirmedFollowed != nextFollowed) {
                    applyPluginArtistStarOptimistic(key, artist, confirmedFollowed)
                }
                pluginCoordinator.persistFollowedArtistsMutation(artist.serverId, artist, confirmedFollowed)
            }.onFailure { err ->
                applyPluginArtistStarOptimistic(key, artist, currentlyFollowed)
                emitPluginMutationFailure(err, fallback = str(R.string.bm_mutation_artist_follow_failed))
            }
        }
    }

    private fun applyPluginArtistStarOptimistic(key: DetailRouteKey, artist: Artist, followed: Boolean) {
        synchronized(detailCoordinator.commitLock) {
            detailCoordinator.artistStarOverlay.recordToggle(key, followed)
            detailCoordinator.artistDetailCache.updateSummaryIfPresent(key) { current ->
                current.copy(isStarred = followed)
            }
            detailCoordinator.artistDetailCache.updateDetailIfPresent(key) { current ->
                current.copy(artist = current.artist.copy(isStarred = followed))
            }
        }
        pluginCoordinator.updateState { state ->
            if (state.serverId == artist.serverId) state.withArtistFollowedOptimistic(artist, followed) else state
        }
    }

    fun toggleSubscribePluginPlaylist(playlist: Playlist) {
        if (!playlist.serverId.isPluginId) return
        val source = sourceRegistry?.getSource(playlist.serverId)
        val caps = source?.capabilities ?: pluginCoordinator.pluginLibraryState.value.capabilities
        if (source == null || !caps.supportsCollectionSaveMutation) {
            _pluginMutationNotices.trySend(PluginMutationNotice(str(R.string.bm_mutation_playlist_sub_unsupported)))
            return
        }
        val snapshot = pluginCoordinator.pluginLibraryState.value
        if (snapshot.serverId == playlist.serverId && snapshot.supportsUserAuth && !snapshot.isLoggedIn) {
            _pluginMutationNotices.trySend(PluginMutationNotice(str(R.string.bm_mutation_login_required), isError = true, requiresAuth = true))
            return
        }
        val currentlySubscribed = snapshot.serverId == playlist.serverId &&
            snapshot.isPlaylistSubscribed(playlist.id)
        val nextSubscribed = !currentlySubscribed
        val epoch = sessionCoordinator.currentEpoch()

        detailCoordinator.savedCheckCache.invalidate(playlist.serverId, PluginCollectionType.PLAYLIST, playlist.id)
        pluginCoordinator.updateState { state ->
            if (state.serverId == playlist.serverId) {
                state.withPlaylistSubscribedOptimistic(playlist, nextSubscribed)
            } else {
                state
            }
        }
        scope.launch {
            val result = runCatchingCancellable {
                source.setCollectionSaved(PluginCollectionType.PLAYLIST, playlist.id, nextSubscribed).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, playlist.serverId)) return@launch
            result.onSuccess { confirmed ->
                if (confirmed != nextSubscribed) {
                    pluginCoordinator.updateState { state ->
                        if (state.serverId == playlist.serverId) {
                            state.withPlaylistSubscribedOptimistic(playlist, confirmed)
                        } else {
                            state
                        }
                    }
                }
                pluginCoordinator.persistPlaylistsMutation(playlist.serverId) { existing ->
                    val nextSub = if (confirmed) {
                        (listOf(playlist) + existing.subscribed.filterNot { it.id == playlist.id }).toImmutableList()
                    } else {
                        existing.subscribed.filterNot { it.id == playlist.id }.toImmutableList()
                    }
                    existing.copy(subscribed = nextSub)
                }
                _pluginMutationNotices.trySend(
                    PluginMutationNotice(
                        str(
                            if (confirmed) R.string.bm_mutation_playlist_subscribed else R.string.bm_mutation_playlist_unsubscribed,
                        ),
                    ),
                )
            }.onFailure { err ->
                pluginCoordinator.updateState { state ->
                    if (state.serverId == playlist.serverId) {
                        state.withPlaylistSubscribedOptimistic(playlist, currentlySubscribed)
                    } else {
                        state
                    }
                }
                emitPluginMutationFailure(err, fallback = str(R.string.bm_mutation_playlist_sub_failed))
            }
        }
    }

    fun deletePluginPlaylist(playlist: Playlist) {
        if (!playlist.serverId.isPluginId) return
        val source = sourceRegistry?.getSource(playlist.serverId)
        val caps = source?.capabilities ?: pluginCoordinator.pluginLibraryState.value.capabilities
        if (source == null || !caps.supportsPlaylistDelete) {
            _pluginMutationNotices.trySend(PluginMutationNotice(str(R.string.bm_mutation_playlist_delete_unsupported)))
            return
        }
        val snapshot = pluginCoordinator.pluginLibraryState.value
        if (snapshot.serverId == playlist.serverId && snapshot.supportsUserAuth && !snapshot.isLoggedIn) {
            _pluginMutationNotices.trySend(PluginMutationNotice(str(R.string.bm_mutation_login_required), isError = true, requiresAuth = true))
            return
        }
        val epoch = sessionCoordinator.currentEpoch()
        val routeKey = DetailRouteKey(serverId = playlist.serverId, entityId = playlist.id)
        detailCoordinator.invalidateDetailFreshness(DetailRefreshEngine.DetailType.PLAYLIST, routeKey)
        detailCoordinator.savedCheckCache.invalidate(playlist.serverId, PluginCollectionType.PLAYLIST, playlist.id)
        pluginCoordinator.updateState { state ->
            if (state.serverId == playlist.serverId) state.withCreatedPlaylistRemoved(playlist.id) else state
        }
        scope.launch {
            val result = runCatchingCancellable {
                source.deletePlaylist(playlist).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, playlist.serverId)) return@launch
            result.onSuccess {
                pluginCoordinator.persistPlaylistsMutation(playlist.serverId) { existing ->
                    existing.copy(created = existing.created.filterNot { it.id == playlist.id }.toImmutableList())
                }
                _pluginMutationNotices.trySend(
                    PluginMutationNotice(str(R.string.bm_mutation_playlist_deleted, playlist.name)),
                )
            }.onFailure { err ->
                pluginCoordinator.updateState { state ->
                    if (state.serverId == playlist.serverId) state.withCreatedPlaylistAdded(playlist) else state
                }
                emitPluginMutationFailure(err, fallback = str(R.string.bm_mutation_playlist_delete_failed))
            }
        }
    }

    fun renamePluginPlaylist(playlist: Playlist, newTitle: String) {
        if (!playlist.serverId.isPluginId) return
        val trimmedTitle = newTitle.trim()
        if (trimmedTitle.isEmpty() || trimmedTitle == playlist.name) return
        val source = sourceRegistry?.getSource(playlist.serverId)
        val caps = source?.capabilities ?: pluginCoordinator.pluginLibraryState.value.capabilities
        if (source == null || !caps.supportsPlaylistRename) {
            _pluginMutationNotices.trySend(PluginMutationNotice(str(R.string.bm_mutation_playlist_rename_unsupported)))
            return
        }
        val snapshot = pluginCoordinator.pluginLibraryState.value
        if (snapshot.serverId == playlist.serverId && snapshot.supportsUserAuth && !snapshot.isLoggedIn) {
            _pluginMutationNotices.trySend(PluginMutationNotice(str(R.string.bm_mutation_login_required), isError = true, requiresAuth = true))
            return
        }
        val previousName = playlist.name
        val routeKey = DetailRouteKey(serverId = playlist.serverId, entityId = playlist.id)
        val epoch = sessionCoordinator.currentEpoch()

        fun applyNameLocally(name: String) {
            pluginCoordinator.updateState { state ->
                if (state.serverId == playlist.serverId) {
                    state.withCreatedPlaylistRenamed(playlist.id, name)
                } else {
                    state
                }
            }
            detailCoordinator.playlistDetailCache.updateSummaryIfPresent(routeKey) { it.copy(name = name) }
            detailCoordinator.playlistDetailCache.updateDetailIfPresent(routeKey) { detail ->
                detail.copy(playlist = detail.playlist.copy(name = name))
            }
        }

        detailCoordinator.invalidateDetailFreshness(DetailRefreshEngine.DetailType.PLAYLIST, routeKey)
        applyNameLocally(trimmedTitle)
        scope.launch {
            val result = runCatchingCancellable {
                source.renamePlaylist(playlist, trimmedTitle).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, playlist.serverId)) return@launch
            result.onSuccess { updated ->
                val resolvedTitle = updated.name.trim().ifBlank { trimmedTitle }
                applyNameLocally(resolvedTitle)
                pluginCoordinator.persistPlaylistsMutation(playlist.serverId) { existing ->
                    existing.copy(
                        created = existing.created.map { pl ->
                            if (pl.id == playlist.id) pl.copy(name = resolvedTitle) else pl
                        }.toImmutableList(),
                    )
                }
                _pluginMutationNotices.trySend(
                    PluginMutationNotice(str(R.string.bm_mutation_playlist_renamed, resolvedTitle)),
                )
            }.onFailure { err ->
                applyNameLocally(previousName)
                emitPluginMutationFailure(err, fallback = str(R.string.bm_mutation_playlist_rename_failed))
            }
        }
    }

    fun reorderPluginPlaylistTrack(playlist: Playlist, fromIndex: Int, toIndex: Int) {
        if (!playlist.serverId.isPluginId) return
        if (fromIndex == toIndex) return
        val source = sourceRegistry?.getSource(playlist.serverId)
        val caps = source?.capabilities ?: pluginCoordinator.pluginLibraryState.value.capabilities
        if (source == null || !caps.supportsPlaylistReorder) {
            _pluginMutationNotices.trySend(PluginMutationNotice(str(R.string.bm_mutation_playlist_reorder_unsupported)))
            return
        }
        val snapshot = pluginCoordinator.pluginLibraryState.value
        if (snapshot.serverId == playlist.serverId && snapshot.supportsUserAuth && !snapshot.isLoggedIn) {
            _pluginMutationNotices.trySend(PluginMutationNotice(str(R.string.bm_mutation_login_required), isError = true, requiresAuth = true))
            return
        }
        val routeKey = DetailRouteKey(serverId = playlist.serverId, entityId = playlist.id)
        val existingDetail = detailCoordinator.playlistDetailCache
            .snapshot(routeKey, PlaylistWithSongs::playlist)
            .detail
            ?: return
        val previousSongs = existingDetail.songs
        val reorderedSongs = movePlaylistTrack(previousSongs, fromIndex, toIndex) ?: return
        val epoch = sessionCoordinator.currentEpoch()

        detailCoordinator.invalidateDetailFreshness(DetailRefreshEngine.DetailType.PLAYLIST, routeKey)
        detailCoordinator.playlistDetailCache.updateDetailIfPresent(routeKey) { detail ->
            detail.copy(songs = reorderedSongs)
        }
        scope.launch {
            val result = runCatchingCancellable {
                source.reorderPlaylistTracks(playlist, fromIndex, toIndex).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, playlist.serverId)) return@launch
            result.onFailure { err ->
                detailCoordinator.playlistDetailCache.updateDetailIfPresent(routeKey) { detail ->
                    detail.copy(songs = previousSongs)
                }
                emitPluginMutationFailure(err, fallback = str(R.string.bm_mutation_playlist_reorder_failed))
            }
        }
    }

    fun onPluginPlaylistCreated(playlist: Playlist) {
        val caps = pluginCoordinator.pluginLibraryState.value.capabilities
        val editable = playlist.copy(isReadOnly = !caps.supportsPlaylistEditTracks)
        pluginCoordinator.updateState { state ->
            if (state.serverId == playlist.serverId) state.withCreatedPlaylistAdded(playlist) else state
        }
        if (playlist.serverId.isPluginId) {
            pluginCoordinator.persistPlaylistsMutation(playlist.serverId) { existing ->
                existing.copy(
                    created = (listOf(editable) + existing.created.filterNot { it.id == editable.id }).toImmutableList(),
                )
            }
        }
    }

    fun onPluginPlaylistTracksMutated(
        serverId: ServerId,
        playlistId: String,
        removedSongId: String? = null,
        removedSongIds: Set<String> = emptySet(),
    ) {
        val key = DetailRouteKey(serverId = serverId, entityId = playlistId)
        val effectiveRemoved = buildSet {
            removedSongId?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
            removedSongIds.forEach { id -> id.trim().takeIf { it.isNotEmpty() }?.let(::add) }
        }
        if (effectiveRemoved.isNotEmpty()) {
            var optimisticCount: Int? = null
            detailCoordinator.playlistDetailCache.updateDetailIfPresent(key) { current ->
                val filtered = current.songs.filterNot { it.id.trim() in effectiveRemoved }.toImmutableList()
                val removedHere = (current.songs.size - filtered.size).coerceAtLeast(1)
                val nextCount = (current.playlist.songCount - removedHere).coerceAtLeast(filtered.size)
                optimisticCount = nextCount
                current.copy(
                    playlist = current.playlist.copy(songCount = nextCount),
                    songs = filtered,
                )
            }
            optimisticCount?.let { nextCount ->
                pluginCoordinator.syncPlaylistSongCount(
                    serverId = serverId,
                    playlistId = playlistId,
                    songCount = nextCount,
                    isComplete = true,
                )
            }
        }
        detailCoordinator.invalidateDetailFreshness(DetailRefreshEngine.DetailType.PLAYLIST, key)
        detailCoordinator.launchPlaylistRefresh(key, force = true)
        pluginCoordinator.ensurePluginPlaylistsLoaded(force = true)
    }

    fun checkPluginPlaylistSaved(serverId: ServerId, playlistId: String) {
        if (!serverId.isPluginId) return
        val state = pluginCoordinator.pluginLibraryState.value
        if (state.serverId != serverId || !state.isLoggedIn) return
        if (state.isPlaylistOwned(playlistId) || !state.capabilities.supportsCollectionSaveMutation) return
        val registry = sourceRegistry ?: return
        val ttlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
        val cacheKey = SavedCheckKey(
            serverId = serverId,
            authRevision = state.authRevision,
            type = PluginCollectionType.PLAYLIST,
            entityId = playlistId,
        )
        if (detailCoordinator.savedCheckCache.getFresh(cacheKey, ttlMs) != null) return
        val epoch = sessionCoordinator.currentEpoch()
        scope.launch {
            val saved = detailCoordinator.savedCheckCache.checkOrJoin(cacheKey, ttlMs) {
                runCatchingCancellable {
                    registry.checkCollectionSaved(serverId, PluginCollectionType.PLAYLIST, playlistId).getOrThrow()
                }.getOrNull()
            } ?: return@launch
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            pluginCoordinator.updateState { cur ->
                if (cur.serverId == serverId) cur.withPlaylistSavedOverride(playlistId, saved) else cur
            }
        }
    }

    fun checkPluginPodcastSubscribed(podcast: Podcast) {
        val serverId = podcast.serverId ?: activeServer.value?.id ?: return
        if (!serverId.isPluginId) return
        val state = pluginCoordinator.pluginLibraryState.value
        if (state.serverId != serverId || !state.isLoggedIn) return
        if (!state.capabilities.supportsCollectionSaveMutation) return
        val registry = sourceRegistry ?: return
        val ttlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
        val cacheKey = SavedCheckKey(
            serverId = serverId,
            authRevision = state.authRevision,
            type = PluginCollectionType.PODCAST,
            entityId = podcast.id,
        )
        if (detailCoordinator.savedCheckCache.getFresh(cacheKey, ttlMs) != null) return
        val epoch = sessionCoordinator.currentEpoch()
        scope.launch {
            val subscribed = detailCoordinator.savedCheckCache.checkOrJoin(cacheKey, ttlMs) {
                runCatchingCancellable {
                    registry.checkPodcastSubscribed(serverId, podcast).getOrThrow()
                }.getOrNull()
            } ?: return@launch
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            pluginCoordinator.updateState { cur ->
                if (cur.serverId == serverId) cur.withPodcastSubscribedOverride(podcast.id, subscribed) else cur
            }
            val key = DetailRouteKey(serverId = serverId, entityId = podcast.id)
            detailCoordinator.podcastDetailCache.updateDetailIfPresent(key) { detail ->
                if (detail.podcast.subscribed != subscribed) {
                    detail.copy(podcast = detail.podcast.copy(subscribed = subscribed))
                } else {
                    detail
                }
            }
        }
    }

    fun toggleSubscribePluginPodcast(podcast: Podcast) {
        val serverId = podcast.serverId ?: activeServer.value?.id ?: return
        if (!serverId.isPluginId) return
        val source = sourceRegistry?.getSource(serverId)
        val caps = source?.capabilities ?: pluginCoordinator.pluginLibraryState.value.capabilities
        if (!caps.supportsCollectionSaveMutation) {
            _pluginMutationNotices.trySend(PluginMutationNotice(str(R.string.bm_mutation_podcast_sub_unsupported)))
            return
        }
        val snapshot = pluginCoordinator.pluginLibraryState.value
        if (snapshot.supportsUserAuth && !snapshot.isLoggedIn) {
            _pluginMutationNotices.trySend(PluginMutationNotice(str(R.string.bm_mutation_login_required), isError = true, requiresAuth = true))
            return
        }
        val currentlySubscribed = if (snapshot.serverId == serverId) {
            snapshot.isPodcastSubscribed(podcast.id)
        } else {
            podcast.subscribed
        }
        val nextSubscribed = !currentlySubscribed
        val normalized = if (podcast.serverId == null) podcast.copy(serverId = serverId) else podcast
        val key = DetailRouteKey(serverId = serverId, entityId = normalized.id)

        fun applyLocal(subscribed: Boolean) {
            pluginCoordinator.updateState { state ->
                if (state.serverId == serverId) {
                    state.withPodcastSubscribedOptimistic(normalized, subscribed)
                } else {
                    state
                }
            }
            detailCoordinator.podcastDetailCache.updateSummaryIfPresent(key) { it.copy(subscribed = subscribed) }
            detailCoordinator.podcastDetailCache.updateDetailIfPresent(key) {
                it.copy(podcast = it.podcast.copy(subscribed = subscribed))
            }
        }

        detailCoordinator.savedCheckCache.invalidate(serverId, PluginCollectionType.PODCAST, normalized.id)
        applyLocal(nextSubscribed)
        val epoch = sessionCoordinator.currentEpoch()
        scope.launch {
            val result = runCatchingCancellable {
                source?.setPodcastSubscribed(normalized, nextSubscribed)?.getOrThrow()
                    ?: error(str(R.string.bm_mutation_plugin_not_ready))
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            result.onSuccess { confirmed ->
                if (confirmed != nextSubscribed) {
                    applyLocal(confirmed)
                }
                pluginCoordinator.persistSubscribedPodcastsMutation(serverId, normalized, confirmed)
                _pluginMutationNotices.trySend(
                    PluginMutationNotice(
                        str(
                            if (confirmed) R.string.bm_mutation_podcast_subscribed else R.string.bm_mutation_podcast_unsubscribed,
                        ),
                    ),
                )
            }.onFailure { err ->
                applyLocal(currentlySubscribed)
                emitPluginMutationFailure(err, fallback = str(R.string.bm_mutation_podcast_sub_failed))
            }
        }
    }

    private fun emitPluginMutationFailure(err: Throwable, fallback: String) {
        val authFailure = isPluginAuthFailure(err)
        val setupFailure = isPluginSetupFailure(err)
        val message = when {
            authFailure -> str(R.string.bm_mutation_auth_expired)
            setupFailure -> str(R.string.bm_mutation_setup_required)
            else -> err.message?.takeIf { it.isNotBlank() && it.length <= 60 } ?: fallback
        }
        _pluginMutationNotices.trySend(
            PluginMutationNotice(
                message = message,
                isError = true,
                requiresAuth = authFailure,
                requiresSetup = setupFailure,
            ),
        )
    }
}
