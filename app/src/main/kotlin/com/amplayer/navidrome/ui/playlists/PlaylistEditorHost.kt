package com.amplayer.navidrome.ui.playlists

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.database.recommendations.DailyRecommendationStore
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.data.recommendations.isHiddenSystemRecommendationPlaylist
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Optional
import javax.inject.Inject
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal val LocalPlaylistActions = staticCompositionLocalOf<PlaylistActions> { error("Playlist editor is missing") }

@get:StringRes
internal val Playlist.storageLabelRes: Int
    get() = when {
        isDevicePlaylist -> R.string.playlist_scope_device_only
        serverId.isLocalFolderId -> R.string.playlist_scope_m3u_readonly
        serverId.isPluginId -> R.string.playlist_scope_plugin
        isPublic -> R.string.playlist_scope_server_public
        else -> R.string.playlist_scope_server
    }

internal val Playlist.storageLabel: String
    @Composable get() = stringResource(storageLabelRes)

@HiltViewModel
class PlaylistEditorViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val library: LibraryRepository,
    private val dailyRecommendationStore: DailyRecommendationStore,
    optionalSourceRegistry: Optional<SourceRegistry>,
    optionalPluginManager: Optional<PluginManager>,
    pluginMutationService: PluginPlaylistMutationService,
) : ViewModel() {
    private val pluginManager: PluginManager? = optionalPluginManager.orElse(null)
    internal val editor = PlaylistEditor(
        scope = viewModelScope,
        library = library,
        onSongsAddedToPlaylist = ::recordAddToPlaylistIntent,
        sourceRegistry = optionalSourceRegistry.orElse(null),
        isPluginLoggedIn = { serverId ->
            pluginManager?.installedPlugins?.value
                ?.firstOrNull { it.serverId == serverId }
                ?.authState?.loggedIn == true
        },
        appContext = context,
        pluginMutationService = pluginMutationService,
    )
    internal fun writablePlaylists(id: ServerId) = library.observeWritablePlaylists(id)
    internal fun writablePlaylistIds(id: ServerId): Flow<Set<String>> =
        library.observeWritablePlaylists(id)
            .map { playlists -> playlists.mapTo(HashSet(playlists.size)) { it.id } }
            .distinctUntilChanged()

    private fun recordAddToPlaylistIntent(serverId: ServerId, songs: List<Song>) {
        if (songs.isEmpty()) return
        val targets = songs.asSequence()
            .filter { it.serverId == serverId && it.id.isNotBlank() }
            .distinctBy { it.id }
            .take(24)
            .toList()
        if (targets.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            for (song in targets) {
                try {
                    dailyRecommendationStore.recordIntentEvent(
                        serverId = serverId,
                        songId = song.id,
                        outcome = DailyRecommendationListenEventEntity.ADD_TO_PLAYLIST,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Best-effort intent capture; ignore revoked tokens or transient store failures.
                }
            }
        }
    }
}

@Composable
internal fun PlaylistEditorHost(
    viewModel: PlaylistEditorViewModel,
    activeServer: ServerId?,
    libraryBrowseViewModel: LibraryBrowseViewModel? = null,
) {
    val editor = viewModel.editor
    val pluginLibrary = libraryBrowseViewModel?.pluginLibraryState?.collectAsStateWithLifecycle()?.value
    SideEffect {
        editor.setServer(activeServer)
        editor.setPluginLoginOverride(
            serverId = activeServer?.takeIf { it.isPluginId },
            loggedIn = pluginLibrary?.takeIf { it.serverId == activeServer }?.isLoggedIn,
        )
        if (libraryBrowseViewModel != null) {
            editor.onPluginCreatedCallback = libraryBrowseViewModel::onPluginPlaylistCreated
            editor.onPluginTracksMutatedCallback = { srv, plId, removedSongId ->
                libraryBrowseViewModel.onPluginPlaylistTracksMutated(srv, plId, removedSongId = removedSongId)
            }
            editor.onPluginTracksRemovedCallback = { srv, plId, removedIds ->
                libraryBrowseViewModel.onPluginPlaylistTracksMutated(srv, plId, removedSongIds = removedIds)
            }
            editor.onEnsurePluginPlaylistsLoadedCallback = { _, force ->
                libraryBrowseViewModel.ensurePluginPlaylistsLoaded(force = force)
            }
            editor.cachedPluginPlaylistSongsProvider = libraryBrowseViewModel::cachedPluginPlaylistSongsSnapshot
        }
    }
    val toastController = LocalWeiloToastController.current
    LaunchedEffect(editor, toastController) {
        editor.notices.collect { notice ->
            when (notice.tone) {
                PlaylistNoticeTone.SUCCESS -> toastController.showSuccess(notice.message)
                PlaylistNoticeTone.ERROR -> toastController.showError(notice.message)
                PlaylistNoticeTone.INFO -> toastController.showInfo(notice.message)
            }
        }
    }
    val draft by editor.draft.collectAsStateWithLifecycle()
    val isRefreshingSubsonicPlaylists by editor.loadingPlaylists.collectAsStateWithLifecycle()
    val subsonicPlaylistsError by editor.playlistsLoadError.collectAsStateWithLifecycle()
    val activeDraft = draft?.takeIf { it.serverId == activeServer }
    var lastDraft by remember { mutableStateOf<PlaylistDraft?>(null) }
    if (activeDraft != null) {
        lastDraft = activeDraft
    }
    val current = lastDraft ?: return
    val visible = activeDraft != null
    key(current.serverId) {
        val localAndSubsonicPlaylists = if (current.creating || !visible) emptyList() else {
            remember(viewModel, current.serverId) { viewModel.writablePlaylists(current.serverId) }
                .collectAsStateWithLifecycle(initialValue = persistentListOf()).value
        }
        val isPlugin = current.serverId.isPluginId
        val pluginReady = isPlugin && pluginLibrary?.serverId == current.serverId && pluginLibrary.isLoggedIn
        LaunchedEffect(visible, current.serverId, current.creating, pluginReady) {
            if (visible && !current.creating && isPlugin && pluginReady) {
                libraryBrowseViewModel?.ensurePluginPlaylistsLoaded()
            }
        }
        val canEditPluginTracks = pluginReady && pluginLibrary?.capabilities?.supportsPlaylistEditTracks == true
        val canCreatePluginPlaylist = pluginReady &&
            pluginLibrary?.capabilities?.supportsPlaylistCreate == true &&
            (current.songs.isEmpty() || canEditPluginTracks)
        val playlists = remember(isPlugin, canEditPluginTracks, pluginLibrary?.createdPlaylists, localAndSubsonicPlaylists) {
            if (!isPlugin) {
                localAndSubsonicPlaylists.filterNot(::isHiddenSystemRecommendationPlaylist)
            } else {
                val created = if (canEditPluginTracks) pluginLibrary?.createdPlaylists.orEmpty() else emptyList()
                val deviceOnly = localAndSubsonicPlaylists.filter { it.isDevicePlaylist }
                (created + deviceOnly).distinctBy { it.id }
            }
        }
        LaunchedEffect(visible, current.serverId, current.creating, current.songs, playlists) {
            if (visible && !current.creating && current.songs.isNotEmpty()) {
                editor.resolveMembershipFor(playlists)
            }
        }
        val isLoadingPlaylists = isRefreshingSubsonicPlaylists ||
            (isPlugin && pluginLibrary?.serverId == current.serverId && pluginLibrary.isLoadingPlaylists)
        val playlistsLoadError = if (isPlugin) {
            pluginLibrary?.takeIf { it.serverId == current.serverId }?.playlistsError
        } else {
            subsonicPlaylistsError
        }
        PlaylistEditorDialog(
            visible = visible,
            creating = current.creating,
            initialName = current.initialName,
            hasSongs = current.songs.isNotEmpty(),
            hasCreatedRemotePlaylist = current.createdPluginPlaylist != null,
            playlists = playlists,
            containingPlaylistIds = current.containingPlaylistIds,
            isLoadingPlaylists = isLoadingPlaylists,
            playlistsLoadError = playlistsLoadError,
            onRetryLoadPlaylists = { editor.ensurePlaylistsLoaded(current.serverId, force = true) },
            busy = current.busy,
            error = current.error,
            online = !current.serverId.isLocalFolderId && (!isPlugin || canCreatePluginPlaylist),
            deviceOnly = current.deviceOnly,
            onDeviceOnlyChange = editor::chooseDevice,
            offerDeviceFallback = current.fallbackName != null,
            onDeviceFallback = editor::saveFallback,
            onNew = editor::newWithSongs,
            onCreate = editor::createNamed,
            onSelect = editor::select,
            onSelectMultiple = editor::selectMultiple,
            onApplyMultiSelect = { selectedIds ->
                editor.applyMultiSelectChanges(playlists, selectedIds)
            },
            failedBatchPlaylistIds = current.failedBatchPlaylistIds,
            failedBatchSelectedIds = current.failedBatchSelectedIds,
            onDismiss = editor::dismiss,
        )
    }
}
