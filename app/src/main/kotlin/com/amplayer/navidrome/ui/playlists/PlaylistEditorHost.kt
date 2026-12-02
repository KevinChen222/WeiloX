package com.amplayer.navidrome.ui.playlists

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal val LocalPlaylistActions = staticCompositionLocalOf<PlaylistActions> { error("Playlist editor is missing") }

internal val Playlist.storageLabel: String
    get() = when {
        isDevicePlaylist -> "仅本设备"
        serverId.isLocalFolderId -> "M3U · 只读"
        isPublic -> "服务端公开"
        else -> "服务端"
    }

@HiltViewModel
class PlaylistEditorViewModel @Inject constructor(private val library: LibraryRepository) : ViewModel() {
    internal val editor = PlaylistEditor(viewModelScope, library)
    internal fun writablePlaylists(id: ServerId) = library.observeWritablePlaylists(id)
    internal fun writablePlaylistIds(id: ServerId): Flow<Set<String>> =
        library.observeWritablePlaylists(id)
            .map { playlists -> playlists.mapTo(HashSet(playlists.size)) { it.id } }
            .distinctUntilChanged()
}

@Composable
internal fun PlaylistEditorHost(viewModel: PlaylistEditorViewModel, activeServer: ServerId?) {
    val editor = viewModel.editor
    SideEffect { editor.setServer(activeServer) }
    val context = LocalContext.current
    LaunchedEffect(editor, context) {
        editor.messages.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }
    val draft by editor.draft.collectAsStateWithLifecycle()
    val current = draft?.takeIf { it.serverId == activeServer } ?: return
    key(current.serverId) {
        val playlists = if (current.creating) emptyList() else {
            remember(viewModel, current.serverId) { viewModel.writablePlaylists(current.serverId) }
                .collectAsStateWithLifecycle(initialValue = persistentListOf()).value
        }
        PlaylistEditorDialog(
            creating = current.creating,
            initialName = current.initialName,
            hasSongs = current.songs.isNotEmpty(),
            playlists = playlists,
            busy = current.busy,
            error = current.error,
            online = !current.serverId.isLocalFolderId,
            deviceOnly = current.deviceOnly,
            onDeviceOnlyChange = editor::chooseDevice,
            offerDeviceFallback = current.fallbackName != null,
            onDeviceFallback = editor::saveFallback,
            onNew = editor::newWithSongs,
            onCreate = editor::createNamed,
            onSelect = editor::select,
            onDismiss = editor::dismiss,
        )
    }
}
