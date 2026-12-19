package com.amplayer.navidrome.ui.playlists

import android.content.Context
import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OnlinePlaylistSyncException
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.PlaylistPrivacyException
import com.amplayer.navidrome.core.subsonic.PrivatePlaylistCreationUnsupportedException
import com.amplayer.navidrome.core.subsonic.isPlaylistPermissionDenied
import com.amplayer.navidrome.ui.AlbumCacheCompleteness
import com.amplayer.navidrome.ui.classifyAlbumCacheCompleteness
import com.amplayer.navidrome.ui.plugin.PluginTrackListPaginationState
import com.amplayer.navidrome.ui.plugin.collectBoundedPluginSongs
import com.amplayer.navidrome.ui.plugin.isPluginAuthFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

internal interface PlaylistActions {
    fun create(serverId: ServerId)
    fun add(songs: List<Song>)
    fun addAlbum(album: Album)
    fun removeFromPlaylist(playlist: Playlist, song: Song, index: Int) = Unit
}

internal enum class PlaylistNoticeTone {
    SUCCESS,
    INFO,
    ERROR,
}

@Immutable
internal data class PlaylistEditorNotice(
    val message: String,
    val tone: PlaylistNoticeTone,
)

@Immutable
internal data class PlaylistDraft(
    val serverId: ServerId,
    val songs: List<Song>,
    val creating: Boolean,
    val deviceOnly: Boolean = serverId.isLocalFolderId,
    val busy: Boolean = false,
    val error: String? = null,
    val fallbackName: String? = null,
    val initialName: String = "",
    val createdPluginPlaylist: Playlist? = null,
    val failedBatchPlaylistIds: Set<String> = emptySet(),
)

/** Main-thread editor shared by library, album, track and Now Playing actions. */
internal class PlaylistEditor(
    private val scope: CoroutineScope,
    private val library: LibraryRepository,
    private val onSongsAddedToPlaylist: (ServerId, List<Song>) -> Unit = { _, _ -> },
    private val sourceRegistry: SourceRegistry? = null,
    private val isPluginLoggedIn: (ServerId) -> Boolean = { false },
    private val onPluginPlaylistCreated: (Playlist) -> Unit = {},
    private val onPluginPlaylistTracksMutated: (ServerId, String, String?) -> Unit = { _, _, _ -> },
    private val onEnsurePluginPlaylistsLoaded: (ServerId, Boolean) -> Unit = { _, _ -> },
    private val appContext: Context? = null,
) : PlaylistActions {
    private val mutableDraft = MutableStateFlow<PlaylistDraft?>(null)
    val draft = mutableDraft.asStateFlow()
    private val mutableLoadingPlaylists = MutableStateFlow(false)
    val loadingPlaylists = mutableLoadingPlaylists.asStateFlow()
    private val mutablePlaylistsLoadError = MutableStateFlow<String?>(null)
    val playlistsLoadError = mutablePlaylistsLoadError.asStateFlow()
    private val feedback = Channel<PlaylistEditorNotice>(Channel.BUFFERED)
    val notices = feedback.receiveAsFlow()
    val messages = notices.map { it.message }
    private var activeServer: ServerId? = null
    private var pluginLoginOverride: Pair<ServerId, Boolean>? = null
    private var playlistRefreshJob: Job? = null
    private var playlistRefreshServer: ServerId? = null
    private var playlistRefreshToken: Long = 0L
    internal var onPluginCreatedCallback: (Playlist) -> Unit = onPluginPlaylistCreated
    internal var onPluginTracksMutatedCallback: (ServerId, String, String?) -> Unit = onPluginPlaylistTracksMutated
    internal var onEnsurePluginPlaylistsLoadedCallback: (ServerId, Boolean) -> Unit = onEnsurePluginPlaylistsLoaded

    private fun str(resId: Int, fallback: String): String =
        appContext?.getString(resId) ?: fallback

    private fun str(resId: Int, fallback: String, vararg args: Any): String =
        appContext?.getString(resId, *args) ?: fallback

    private fun pluginCapabilities(serverId: ServerId): SourceCapabilities? =
        if (serverId.isPluginId) sourceRegistry?.capabilitiesFor(serverId) else null

    private fun isPluginAuthenticated(serverId: ServerId): Boolean =
        pluginLoginOverride?.takeIf { it.first == serverId }?.second ?: isPluginLoggedIn(serverId)

    internal fun canCreateOnline(serverId: ServerId, hasSongs: Boolean = false): Boolean {
        if (serverId.isLocalFolderId) return false
        if (!serverId.isPluginId) return true
        if (!isPluginAuthenticated(serverId)) return false
        val caps = pluginCapabilities(serverId) ?: return false
        if (!caps.supportsPlaylistCreate) return false
        return !hasSongs || caps.supportsPlaylistEditTracks
    }

    private fun defaultDeviceOnlyFor(serverId: ServerId, hasSongs: Boolean = false): Boolean =
        !canCreateOnline(serverId = serverId, hasSongs = hasSongs)

    fun setPluginLoginOverride(serverId: ServerId?, loggedIn: Boolean?) {
        pluginLoginOverride = if (serverId != null && loggedIn != null) serverId to loggedIn else null
        val current = mutableDraft.value
        if (current != null && !current.busy && current.serverId == serverId &&
            !current.deviceOnly && defaultDeviceOnlyFor(current.serverId, current.songs.isNotEmpty())
        ) {
            mutableDraft.value = current.copy(deviceOnly = true)
        }
    }

    fun setServer(id: ServerId?) {
        if (activeServer == id) return
        activeServer = id
        if (pluginLoginOverride?.first != id) {
            pluginLoginOverride = null
        }
        cancelPlaylistRefresh()
        mutableDraft.value = null
    }

    /**
     * Proactively refreshes playlists for [serverId] when opening the Add-to-Playlist picker so
     * users never have to visit Library -> Playlists first. Single-flight deduplicated per server.
     */
    fun ensurePlaylistsLoaded(serverId: ServerId, force: Boolean = false) {
        if (serverId != activeServer) return
        if (serverId.isLocalFolderId) {
            mutableLoadingPlaylists.value = false
            mutablePlaylistsLoadError.value = null
            return
        }
        if (serverId.isPluginId) {
            onEnsurePluginPlaylistsLoadedCallback(serverId, force)
            return
        }
        if (!force && playlistRefreshJob?.isActive == true && playlistRefreshServer == serverId) return
        playlistRefreshJob?.cancel()
        val token = ++playlistRefreshToken
        playlistRefreshServer = serverId
        mutableLoadingPlaylists.value = true
        mutablePlaylistsLoadError.value = null
        playlistRefreshJob = scope.launch {
            try {
                val result = try {
                    library.refreshPlaylists(serverId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
                if (playlistRefreshToken != token || activeServer != serverId) return@launch
                mutablePlaylistsLoadError.value = if (result.isFailure) {
                    str(
                        R.string.playlist_dialog_load_failed,
                        "Unable to load playlists. Tap Retry to try again.",
                    )
                } else {
                    null
                }
            } finally {
                if (playlistRefreshToken == token) {
                    mutableLoadingPlaylists.value = false
                }
            }
        }
    }

    private fun cancelPlaylistRefresh() {
        playlistRefreshToken++
        playlistRefreshJob?.cancel()
        playlistRefreshJob = null
        playlistRefreshServer = null
        mutableLoadingPlaylists.value = false
        mutablePlaylistsLoadError.value = null
    }

    override fun create(serverId: ServerId) {
        if (canOpen(serverId)) {
            mutableDraft.value = PlaylistDraft(
                serverId = serverId,
                songs = emptyList(),
                creating = true,
                deviceOnly = defaultDeviceOnlyFor(serverId, hasSongs = false),
            )
        }
    }

    override fun add(songs: List<Song>) {
        val id = songs.firstOrNull()?.serverId
            ?: return notify(
                str(R.string.playlist_editor_no_songs, "No tracks available to add"),
                PlaylistNoticeTone.ERROR,
            )
        if (!canOpen(id)) return
        if (songs.any { it.serverId != id }) {
            return notify(
                str(R.string.playlist_editor_same_library_required, "Please select tracks from the same music library"),
                PlaylistNoticeTone.ERROR,
            )
        }
        val snapshotSongs = songs.toList()
        mutableDraft.value = PlaylistDraft(
            serverId = id,
            songs = snapshotSongs,
            creating = false,
            deviceOnly = defaultDeviceOnlyFor(id, hasSongs = snapshotSongs.isNotEmpty()),
        )
        ensurePlaylistsLoaded(id)
    }

    override fun addAlbum(album: Album) {
        if (!canOpen(album.serverId)) return
        val loading = PlaylistDraft(album.serverId, emptyList(), creating = false, busy = true)
        mutableDraft.value = loading
        scope.launch {
            try {
                val detail = if (album.serverId.isPluginId) {
                    val registry = sourceRegistry ?: error("Plugin runtime unavailable")
                    val firstPage = registry.getAlbumDetail(album.serverId, album, page = 1).getOrThrow()
                    val initialPagination = PluginTrackListPaginationState.fromInitialAlbumDetail(firstPage)
                    val expanded = collectBoundedPluginSongs(
                        initialSongs = firstPage.songs,
                        initialPagination = initialPagination,
                        isStillCurrent = { mutableDraft.value === loading },
                        fetchPage = { page -> registry.getAlbumSongs(album.serverId, firstPage.album, page = page) },
                    )
                    firstPage.toAlbumWithSongs().copy(songs = expanded.songs)
                } else {
                    val cached = library.observeAlbumDetail(album.serverId, album.id).first()
                    // An album summary or partially cached search result is not the entire track list.
                    when (classifyAlbumCacheCompleteness(album, cached)) {
                        is AlbumCacheCompleteness.Complete -> cached!!
                        is AlbumCacheCompleteness.UnknownCompleteness -> {
                            val refreshed = library.refreshAlbumDetail(album.serverId, album.id).getOrNull()
                            refreshed?.takeIf { it.songs.isNotEmpty() } ?: cached!!
                        }
                        is AlbumCacheCompleteness.Partial,
                        AlbumCacheCompleteness.Empty,
                        -> library.refreshAlbumDetail(album.serverId, album.id).getOrThrow()
                    }
                }
                if (mutableDraft.value !== loading) return@launch
                mutableDraft.value = null
                if (detail.album.id == album.id && detail.songs.all { it.serverId == album.serverId }) {
                    add(detail.songs)
                } else {
                    notify(
                        str(R.string.playlist_editor_album_mismatch, "Album tracks do not match the current music library"),
                        PlaylistNoticeTone.ERROR,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (mutableDraft.value === loading) {
                    mutableDraft.value = null
                    notify(
                        str(R.string.playlist_editor_album_load_failed, "Unable to load album tracks. Please try again."),
                        PlaylistNoticeTone.ERROR,
                    )
                }
            }
        }
    }

    override fun removeFromPlaylist(playlist: Playlist, song: Song, index: Int) {
        if (playlist.serverId != activeServer) {
            notify(
                str(R.string.playlist_editor_switch_library, "Please switch to the music library containing these tracks"),
                PlaylistNoticeTone.ERROR,
            )
            return
        }
        val device = playlist.isDevicePlaylist
        if (playlist.serverId.isLocalFolderId && !device) return
        if (playlist.serverId.isPluginId && !device) {
            if (pluginCapabilities(playlist.serverId)?.supportsPlaylistEditTracks != true) {
                notify(
                    str(R.string.playlist_editor_plugin_not_editable, "This plugin does not support editing playlist tracks"),
                    PlaylistNoticeTone.INFO,
                )
                return
            }
            scope.launch {
                try {
                    sourceRegistry?.removeSongsFromPlaylist(playlist.serverId, playlist, listOf(song))?.getOrThrow()
                        ?: error("Plugin runtime unavailable")
                    onPluginTracksMutatedCallback(playlist.serverId, playlist.id, song.id)
                    notify(
                        str(R.string.playlist_editor_removed, "Removed from \"${playlist.name}\"", playlist.name),
                        PlaylistNoticeTone.SUCCESS,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    notify(
                        if (isPluginAuthFailure(e)) {
                            str(R.string.playlist_editor_auth_expired, "Session expired. Please sign in again.")
                        } else {
                            str(R.string.playlist_editor_remove_failed, "Unable to remove track from playlist. Please try again.")
                        },
                        PlaylistNoticeTone.ERROR,
                    )
                }
            }
            return
        }
        scope.launch {
            try {
                val removed = if (device) {
                    library.removeSongFromDevicePlaylist(playlist.serverId, playlist.id, song.id, index).getOrThrow()
                } else {
                    library.removeSongFromOnlinePlaylist(playlist.serverId, playlist.id, song.id, index).getOrThrow()
                }
                if (removed) {
                    notify(
                        str(R.string.playlist_editor_removed, "Removed from \"${playlist.name}\"", playlist.name),
                        PlaylistNoticeTone.SUCCESS,
                    )
                } else {
                    notify(
                        str(
                            R.string.playlist_editor_song_not_in_playlist,
                            "Track is not in \"${playlist.name}\"",
                            playlist.name,
                        ),
                        PlaylistNoticeTone.INFO,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: OnlinePlaylistSyncException) {
                notify(
                    str(R.string.playlist_editor_saved_refresh_library, "Saved on server. Refresh your library to view changes."),
                    PlaylistNoticeTone.SUCCESS,
                )
            } catch (e: Exception) {
                notify(
                    when {
                        !device && e.isPlaylistPermissionDenied() ->
                            str(R.string.playlist_editor_remove_denied, "Unable to modify this playlist; the server restricts writes.")
                        device ->
                            str(R.string.playlist_editor_remove_device_failed, "Unable to remove from device playlist. Please try again.")
                        else ->
                            str(R.string.playlist_editor_remove_network_failed, "Unable to remove track. Check your connection and try again.")
                    },
                    PlaylistNoticeTone.ERROR,
                )
            }
        }
    }

    fun newWithSongs() = edit {
        it.copy(
            creating = true,
            deviceOnly = it.deviceOnly || defaultDeviceOnlyFor(it.serverId, it.songs.isNotEmpty()),
            error = null,
            fallbackName = null,
        )
    }

    fun chooseDevice(only: Boolean) = edit {
        val forcedDeviceOnly = defaultDeviceOnlyFor(it.serverId, it.songs.isNotEmpty())
        val nextDeviceOnly = forcedDeviceOnly || only
        it.copy(
            deviceOnly = nextDeviceOnly,
            createdPluginPlaylist = if (nextDeviceOnly) null else it.createdPluginPlaylist,
            error = null,
            fallbackName = null,
        )
    }

    fun dismiss() {
        if (mutableDraft.value?.busy != true) {
            cancelPlaylistRefresh()
            mutableDraft.value = null
        }
    }

    fun createNamed(input: String) {
        val current = mutableDraft.value?.takeIf { it.creating && !it.busy } ?: return
        val effectiveName = current.createdPluginPlaylist?.name ?: input.trim()
        if (effectiveName.isEmpty()) {
            return edit { it.copy(error = str(R.string.playlist_editor_enter_name, "Please enter a playlist name")) }
        }
        createNamed(current, effectiveName, current.deviceOnly)
    }

    fun saveFallback(input: String? = null) {
        val current = mutableDraft.value?.takeUnless { it.busy } ?: return
        val previousName = current.fallbackName ?: return
        val name = if (current.creating && input != null) input.trim() else previousName
        if (name.isEmpty()) {
            return edit { it.copy(error = str(R.string.playlist_editor_enter_name, "Please enter a playlist name")) }
        }
        createNamed(
            current.copy(
                creating = true,
                deviceOnly = true,
                initialName = name,
                createdPluginPlaylist = null,
            ),
            name,
            deviceOnly = true,
        )
    }

    private fun createNamed(current: PlaylistDraft, name: String, deviceOnly: Boolean) {
        val effectiveDeviceOnly = deviceOnly || defaultDeviceOnlyFor(current.serverId, current.songs.isNotEmpty())
        var createdForRetry: Playlist? = current.createdPluginPlaylist?.takeIf { !effectiveDeviceOnly }
        submit(
            current = current.copy(deviceOnly = effectiveDeviceOnly),
            name = name,
            deviceOnly = effectiveDeviceOnly,
            resolveFailedDraft = { failedBase, err ->
                val committed = createdForRetry
                if (committed != null) {
                    failedBase.copy(
                        createdPluginPlaylist = committed,
                        initialName = committed.name,
                        error = if (isPluginAuthFailure(err)) {
                            str(
                                R.string.playlist_editor_created_auth_expired,
                                "Playlist created, but session expired. Sign in again to retry adding tracks.",
                            )
                        } else {
                            str(
                                R.string.playlist_editor_created_add_failed,
                                "Playlist created, but failed to add tracks. Please retry.",
                            )
                        },
                        fallbackName = committed.name,
                    )
                } else {
                    failedBase
                }
            },
        ) {
            if (current.serverId.isPluginId && !effectiveDeviceOnly) {
                val registry = sourceRegistry ?: error("Plugin runtime unavailable")
                val created = createdForRetry ?: registry.createPlaylist(
                    current.serverId,
                    PluginPlaylistCreateRequest(title = name),
                ).getOrThrow().also { newlyCreated ->
                    createdForRetry = newlyCreated
                    onPluginCreatedCallback(newlyCreated)
                }
                if (current.songs.isNotEmpty()) {
                    registry.addSongsToPlaylist(current.serverId, created, current.songs).getOrThrow()
                    onPluginTracksMutatedCallback(current.serverId, created.id, null)
                    onSongsAddedToPlaylist(current.serverId, current.songs)
                }
                return@submit PlaylistEditorNotice(
                    str(R.string.playlist_editor_created, "Created playlist \"${created.name}\"", created.name),
                    PlaylistNoticeTone.SUCCESS,
                )
            }
            if (effectiveDeviceOnly) library.createDevicePlaylist(current.serverId, name, current.songs).getOrThrow()
            else library.createOnlinePlaylist(current.serverId, name, current.songs).getOrThrow()
            if (current.songs.isNotEmpty()) {
                onSongsAddedToPlaylist(current.serverId, current.songs)
            }
            val msg = if (effectiveDeviceOnly) {
                str(R.string.playlist_editor_created_device, "Created device playlist \"$name\"", name)
            } else {
                str(R.string.playlist_editor_created_private, "Created private playlist \"$name\"", name)
            }
            PlaylistEditorNotice(msg, PlaylistNoticeTone.SUCCESS)
        }
    }

    fun select(playlist: Playlist) {
        val current = mutableDraft.value?.takeIf { !it.creating && !it.busy } ?: return
        if (playlist.serverId != current.serverId || current.songs.isEmpty()) return
        val device = playlist.isDevicePlaylist
        if (current.serverId.isLocalFolderId && !device) return
        if (current.serverId.isPluginId && !device) {
            submit(current, playlist.name, deviceOnly = false) {
                val registry = sourceRegistry ?: error("Plugin runtime unavailable")
                registry.addSongsToPlaylist(current.serverId, playlist, current.songs).getOrThrow()
                onPluginTracksMutatedCallback(current.serverId, playlist.id, null)
                PlaylistEditorNotice(
                    str(R.string.playlist_editor_added, "Added to \"${playlist.name}\"", playlist.name),
                    PlaylistNoticeTone.SUCCESS,
                )
            }
            return
        }
        submit(current, playlist.name, device) {
            val result = if (device) library.addSongsToDevicePlaylist(current.serverId, playlist.id, current.songs)
            else library.addSongsToOnlinePlaylist(current.serverId, playlist.id, current.songs)
            val (added, skipped) = result.getOrThrow()
            if (added > 0) {
                onSongsAddedToPlaylist(current.serverId, current.songs)
            }
            when {
                added == 0 -> PlaylistEditorNotice(
                    str(R.string.playlist_editor_already_in_playlist, "Tracks are already in \"${playlist.name}\"", playlist.name),
                    PlaylistNoticeTone.INFO,
                )
                skipped > 0 -> PlaylistEditorNotice(
                    str(
                        R.string.playlist_editor_added_skipped,
                        "Added $added track(s) to \"${playlist.name}\" ($skipped duplicate(s) skipped)",
                        added,
                        playlist.name,
                        skipped,
                    ),
                    PlaylistNoticeTone.SUCCESS,
                )
                else -> PlaylistEditorNotice(
                    str(R.string.playlist_editor_added, "Added to \"${playlist.name}\"", playlist.name),
                    PlaylistNoticeTone.SUCCESS,
                )
            }
        }
    }

    /**
     * Batch-adds the pending songs to multiple selected [playlists] sequentially, preserving
     * single-playlist semantics when only one target is valid and retaining only failed targets
     * for one-tap retry on partial failure.
     */
    fun selectMultiple(playlists: List<Playlist>) {
        val current = mutableDraft.value?.takeIf { !it.creating && !it.busy } ?: return
        if (current.songs.isEmpty()) return
        val targets = playlists.asSequence()
            .filter { it.serverId == current.serverId }
            .filter { !(current.serverId.isLocalFolderId && !it.isDevicePlaylist) }
            .distinctBy { it.id }
            .toList()
        if (targets.isEmpty()) return
        if (targets.size == 1) {
            select(targets.first())
            return
        }
        val pending = current.copy(
            busy = true,
            error = null,
            fallbackName = null,
            failedBatchPlaylistIds = emptySet(),
        )
        mutableDraft.value = pending
        scope.launch {
            var addedPlaylists = 0
            var alreadyPresentPlaylists = 0
            var syncPendingPlaylists = 0
            var totalAddedTracks = 0
            var anyAuthFailure = false
            val failedTargets = mutableListOf<Playlist>()

            for (playlist in targets) {
                if (mutableDraft.value !== pending) return@launch
                val device = playlist.isDevicePlaylist
                try {
                    if (current.serverId.isPluginId && !device) {
                        val registry = sourceRegistry ?: error("Plugin runtime unavailable")
                        registry.addSongsToPlaylist(current.serverId, playlist, current.songs).getOrThrow()
                        onPluginTracksMutatedCallback(current.serverId, playlist.id, null)
                        addedPlaylists++
                        totalAddedTracks += current.songs.size
                    } else {
                        val result = if (device) {
                            library.addSongsToDevicePlaylist(current.serverId, playlist.id, current.songs)
                        } else {
                            library.addSongsToOnlinePlaylist(current.serverId, playlist.id, current.songs)
                        }
                        val (added, _) = result.getOrThrow()
                        if (added > 0) {
                            addedPlaylists++
                            totalAddedTracks += added
                        } else {
                            alreadyPresentPlaylists++
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: OnlinePlaylistSyncException) {
                    addedPlaylists++
                    syncPendingPlaylists++
                    totalAddedTracks += current.songs.size
                } catch (e: Exception) {
                    failedTargets += playlist
                    if (isPluginAuthFailure(e)) {
                        anyAuthFailure = true
                    }
                }
            }

            if (mutableDraft.value !== pending) return@launch
            if (totalAddedTracks > 0) {
                onSongsAddedToPlaylist(current.serverId, current.songs)
            }
            val completedCount = addedPlaylists + alreadyPresentPlaylists
            if (failedTargets.isEmpty()) {
                mutableDraft.value = null
                val notice = when {
                    addedPlaylists == 0 && alreadyPresentPlaylists > 0 -> PlaylistEditorNotice(
                        str(
                            R.string.playlist_editor_already_in_playlists,
                            "Tracks are already in the selected playlists",
                        ),
                        PlaylistNoticeTone.INFO,
                    )
                    syncPendingPlaylists > 0 -> PlaylistEditorNotice(
                        str(
                            R.string.playlist_editor_saved_refresh_library,
                            "Saved on server. Refresh your library to view changes.",
                        ),
                        PlaylistNoticeTone.SUCCESS,
                    )
                    alreadyPresentPlaylists > 0 -> PlaylistEditorNotice(
                        str(
                            R.string.playlist_editor_added_multiple_with_existing,
                            "Added to $addedPlaylists playlist(s) ($alreadyPresentPlaylists already contained them)",
                            addedPlaylists,
                            alreadyPresentPlaylists,
                        ),
                        PlaylistNoticeTone.SUCCESS,
                    )
                    else -> PlaylistEditorNotice(
                        str(
                            R.string.playlist_editor_added_multiple,
                            "Added to $addedPlaylists playlists",
                            addedPlaylists,
                        ),
                        PlaylistNoticeTone.SUCCESS,
                    )
                }
                notify(notice.message, notice.tone)
            } else {
                val allDeviceOnly = failedTargets.all { it.isDevicePlaylist }
                val errorMsg = when {
                    anyAuthFailure ->
                        str(R.string.playlist_editor_auth_expired, "Session expired. Please sign in again.")
                    completedCount > 0 ->
                        str(
                            R.string.playlist_editor_batch_partial_failed,
                            "Added to $completedCount playlist(s); ${failedTargets.size} failed. Tap again to retry failed playlists.",
                            completedCount,
                            failedTargets.size,
                        )
                    allDeviceOnly ->
                        str(R.string.playlist_editor_save_device_failed, "Failed to save on this device. Please try again.")
                    else ->
                        str(R.string.playlist_editor_save_network_failed, "Failed to save. Check your connection and try again.")
                }
                mutableDraft.value = current.copy(
                    busy = false,
                    error = errorMsg,
                    fallbackName = null,
                    failedBatchPlaylistIds = failedTargets.mapTo(LinkedHashSet(failedTargets.size)) { it.id },
                )
            }
        }
    }

    private fun submit(
        current: PlaylistDraft,
        name: String,
        deviceOnly: Boolean,
        resolveFailedDraft: (PlaylistDraft, Exception) -> PlaylistDraft = { draft, _ -> draft },
        write: suspend () -> PlaylistEditorNotice,
    ) {
        val pending = current.copy(busy = true, error = null, fallbackName = null)
        mutableDraft.value = pending
        scope.launch {
            try {
                val notice = write()
                if (mutableDraft.value === pending) {
                    mutableDraft.value = null
                    notify(notice.message, notice.tone)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (mutableDraft.value !== pending) return@launch
                if (e is OnlinePlaylistSyncException) {
                    mutableDraft.value = null
                    notify(
                        str(R.string.playlist_editor_saved_refresh_library, "Saved on server. Refresh your library to view changes."),
                        PlaylistNoticeTone.SUCCESS,
                    )
                } else {
                    val reason = when {
                        deviceOnly -> null
                        e.isPlaylistPermissionDenied() ->
                            str(R.string.playlist_editor_reason_permission_denied, "The server restricts writes. ")
                        e is PrivatePlaylistCreationUnsupportedException ->
                            str(
                                R.string.playlist_editor_reason_privacy_unsupported,
                                "Could not confirm the server will keep the new playlist private. ",
                            )
                        e is PlaylistPrivacyException && (e.cause != null || e.playlistId == null) ->
                            str(
                                R.string.playlist_editor_reason_privacy_unknown,
                                "Could not verify remote playlist visibility; please check on your server. ",
                            )
                        e is PlaylistPrivacyException ->
                            str(
                                R.string.playlist_editor_reason_privacy_reverted,
                                "The server did not confirm private visibility; the remote playlist was reverted. ",
                            )
                        else -> null
                    }
                    val baseFailed = current.copy(
                        error = when {
                            isPluginAuthFailure(e) ->
                                str(R.string.playlist_editor_auth_expired, "Session expired. Please sign in again.")
                            reason != null -> {
                                if (current.creating) {
                                    str(
                                        R.string.playlist_editor_fallback_create_hint,
                                        "${reason}You can save it as a device-only playlist instead.",
                                        reason,
                                    )
                                } else {
                                    str(
                                        R.string.playlist_editor_fallback_append_hint,
                                        "${reason}You can save the selected tracks as a device-only playlist \"$name\".",
                                        reason,
                                        name,
                                    )
                                }
                            }
                            deviceOnly ->
                                str(R.string.playlist_editor_save_device_failed, "Failed to save on this device. Please try again.")
                            else ->
                                str(R.string.playlist_editor_save_network_failed, "Failed to save. Check your connection and try again.")
                        },
                        fallbackName = name.takeIf { reason != null },
                    )
                    mutableDraft.value = resolveFailedDraft(baseFailed, e)
                }
            }
        }
    }

    private fun edit(transform: (PlaylistDraft) -> PlaylistDraft) {
        mutableDraft.value?.takeUnless { it.busy }?.let { mutableDraft.value = transform(it) }
    }

    private fun canOpen(serverId: ServerId): Boolean {
        if (serverId != activeServer) {
            notify(
                str(R.string.playlist_editor_switch_library, "Please switch to the music library containing these tracks"),
                PlaylistNoticeTone.ERROR,
            )
        }
        return serverId == activeServer && mutableDraft.value?.busy != true
    }

    private fun notify(message: String, tone: PlaylistNoticeTone) {
        feedback.trySend(PlaylistEditorNotice(message, tone))
    }
}
