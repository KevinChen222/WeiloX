package com.amplayer.navidrome.ui.playlists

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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

internal interface PlaylistActions {
    fun create(serverId: ServerId)
    fun add(songs: List<Song>)
    fun addAlbum(album: Album)
    fun removeFromPlaylist(playlist: Playlist, song: Song, index: Int) = Unit
}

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
) : PlaylistActions {
    private val mutableDraft = MutableStateFlow<PlaylistDraft?>(null)
    val draft = mutableDraft.asStateFlow()
    private val feedback = Channel<String>(Channel.BUFFERED)
    val messages = feedback.receiveAsFlow()
    private var activeServer: ServerId? = null
    private var pluginLoginOverride: Pair<ServerId, Boolean>? = null
    internal var onPluginCreatedCallback: (Playlist) -> Unit = onPluginPlaylistCreated
    internal var onPluginTracksMutatedCallback: (ServerId, String, String?) -> Unit = onPluginPlaylistTracksMutated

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
        mutableDraft.value = null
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
        val id = songs.firstOrNull()?.serverId ?: return notify("没有可添加的歌曲")
        if (!canOpen(id)) return
        if (songs.any { it.serverId != id }) return notify("请选择同一音乐库的歌曲")
        val snapshotSongs = songs.toList()
        mutableDraft.value = PlaylistDraft(
            serverId = id,
            songs = snapshotSongs,
            creating = false,
            deviceOnly = defaultDeviceOnlyFor(id, hasSongs = snapshotSongs.isNotEmpty()),
        )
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
                if (detail.album.id == album.id && detail.songs.all { it.serverId == album.serverId }) add(detail.songs)
                else notify("专辑曲目与当前音乐库不匹配")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (mutableDraft.value === loading) {
                    mutableDraft.value = null
                    notify("无法读取专辑曲目，请稍后重试")
                }
            }
        }
    }

    override fun removeFromPlaylist(playlist: Playlist, song: Song, index: Int) {
        if (playlist.serverId != activeServer) {
            notify("请切换到歌曲所属的音乐库")
            return
        }
        val device = playlist.isDevicePlaylist
        if (playlist.serverId.isLocalFolderId && !device) return
        if (playlist.serverId.isPluginId && !device) {
            if (pluginCapabilities(playlist.serverId)?.supportsPlaylistEditTracks != true) {
                notify("当前插件不支持编辑歌单曲目")
                return
            }
            scope.launch {
                try {
                    sourceRegistry?.removeSongsFromPlaylist(playlist.serverId, playlist, listOf(song))?.getOrThrow()
                        ?: error("Plugin runtime unavailable")
                    onPluginTracksMutatedCallback(playlist.serverId, playlist.id, song.id)
                    notify("已从「${playlist.name}」移除")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    notify(
                        if (isPluginAuthFailure(e)) "登录已过期，请重新登录"
                        else "无法从歌单移除歌曲，请稍后重试",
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
                notify(
                    if (removed) "已从「${playlist.name}」移除"
                    else "歌曲不在「${playlist.name}」中",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: OnlinePlaylistSyncException) {
                notify("服务器已保存，请刷新资料库查看")
            } catch (e: Exception) {
                notify(
                    when {
                        !device && e.isPlaylistPermissionDenied() -> "无法修改此歌单，服务器限制写入"
                        device -> "无法从本设备歌单移除，请稍后重试"
                        else -> "无法移除歌曲，请检查连接或稍后重试"
                    },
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

    fun dismiss() { if (mutableDraft.value?.busy != true) mutableDraft.value = null }

    fun createNamed(input: String) {
        val current = mutableDraft.value?.takeIf { it.creating && !it.busy } ?: return
        val effectiveName = current.createdPluginPlaylist?.name ?: input.trim()
        if (effectiveName.isEmpty()) return edit { it.copy(error = "请输入歌单名称") }
        createNamed(current, effectiveName, current.deviceOnly)
    }

    fun saveFallback(input: String? = null) {
        val current = mutableDraft.value?.takeUnless { it.busy } ?: return
        val previousName = current.fallbackName ?: return
        val name = if (current.creating && input != null) input.trim() else previousName
        if (name.isEmpty()) return edit { it.copy(error = "请输入歌单名称") }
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
                            "歌单已创建，登录已过期，请重新登录后重试添加歌曲"
                        } else {
                            "歌单已创建，添加歌曲失败，请重试"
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
                return@submit "已创建歌单「${created.name}」"
            }
            if (effectiveDeviceOnly) library.createDevicePlaylist(current.serverId, name, current.songs).getOrThrow()
            else library.createOnlinePlaylist(current.serverId, name, current.songs).getOrThrow()
            if (current.songs.isNotEmpty()) {
                onSongsAddedToPlaylist(current.serverId, current.songs)
            }
            val where = if (effectiveDeviceOnly) "本设备歌单" else "私有歌单"
            "已创建${where}「$name」"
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
                "已添加到「${playlist.name}」"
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
                added == 0 -> "歌曲已在「${playlist.name}」中"
                skipped > 0 -> "已添加 $added 首到「${playlist.name}」，已跳过 $skipped 首重复歌曲"
                else -> "已添加到「${playlist.name}」"
            }
        }
    }

    private fun submit(
        current: PlaylistDraft,
        name: String,
        deviceOnly: Boolean,
        resolveFailedDraft: (PlaylistDraft, Exception) -> PlaylistDraft = { draft, _ -> draft },
        write: suspend () -> String,
    ) {
        val pending = current.copy(busy = true, error = null, fallbackName = null)
        mutableDraft.value = pending
        scope.launch {
            try {
                val message = write()
                if (mutableDraft.value === pending) {
                    mutableDraft.value = null
                    notify(message)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (mutableDraft.value !== pending) return@launch
                if (e is OnlinePlaylistSyncException) {
                    mutableDraft.value = null
                    notify("服务器已保存，请刷新资料库查看")
                } else {
                    val reason = when {
                        deviceOnly -> null
                        e.isPlaylistPermissionDenied() -> "服务器限制写入。"
                        e is PrivatePlaylistCreationUnsupportedException -> "无法确认服务器会将新歌单设为私有。"
                        e is PlaylistPrivacyException && (e.cause != null || e.playlistId == null) ->
                            "无法确认远端歌单的可见性，请在服务器上检查。"
                        e is PlaylistPrivacyException -> "服务器未确认私有，新建的远端歌单已撤销。"
                        else -> null
                    }
                    val baseFailed = current.copy(
                        error = when {
                            isPluginAuthFailure(e) -> "登录已过期，请重新登录"
                            reason != null -> {
                                if (current.creating) "${reason}可改存为仅本设备歌单。"
                                else "${reason}可将所选歌曲另存为仅本设备歌单「$name」。"
                            }
                            deviceOnly -> "本设备保存失败，请稍后重试"
                            else -> "保存失败，请检查连接或稍后重试"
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
        if (serverId != activeServer) notify("请切换到歌曲所属的音乐库")
        return serverId == activeServer && mutableDraft.value?.busy != true
    }

    private fun notify(message: String) { feedback.trySend(message) }
}
