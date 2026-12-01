package com.amplayer.navidrome.ui.playlists

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmPillButton
import com.amplayer.navidrome.core.designsystem.components.AmTintedPillButton
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassButton
import com.amplayer.navidrome.core.liquidglass.components.liquidGlassSurface
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.model.Playlist

@Composable
internal fun PlaylistEditorDialog(
    creating: Boolean,
    initialName: String,
    hasSongs: Boolean,
    playlists: List<Playlist>,
    busy: Boolean,
    error: String?,
    online: Boolean,
    deviceOnly: Boolean,
    onDeviceOnlyChange: (Boolean) -> Unit,
    offerDeviceFallback: Boolean,
    onDeviceFallback: (String?) -> Unit,
    onNew: () -> Unit,
    onCreate: (String) -> Unit,
    onSelect: (Playlist) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AmTheme.colors
    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = !busy,
            dismissOnClickOutside = !busy,
            decorFitsSystemWindows = false,
        ),
    ) {
        // The activity's backdrop is recorded in a different window.
        CompositionLocalProvider(LocalLiquidBackdrop provides null) {
            Column(
                modifier = Modifier
                    .systemBarsPadding()
                    .displayCutoutPadding()
                    .imePadding()
                    .padding(vertical = 8.dp)
                    .widthIn(max = 440.dp)
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .background(colors.surfaceCard, AmShapes.ContextMenu)
                    .liquidGlassSurface(
                        shape = AmShapes.ContextMenu,
                        tintColor = colors.surfaceElevated.copy(alpha = 0.24f),
                        borderColor = colors.glassBorderHighlight,
                    ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (creating) "新建歌单" else "添加到歌单",
                        modifier = Modifier.weight(1f).semantics { heading() },
                        color = colors.labelPrimary,
                        style = AmTheme.typography.headline,
                    )
                    TextButton(onClick = onDismiss, enabled = !busy) {
                        Text("取消", color = if (busy) colors.labelTertiary else colors.labelSecondary)
                    }
                }
                Box(modifier = Modifier.weight(1f, fill = false)) {
                    if (creating) {
                        PlaylistEditorCreateForm(
                            initialName = initialName,
                            hasSongs = hasSongs,
                            online = online,
                            deviceOnly = deviceOnly,
                            onDeviceOnlyChange = onDeviceOnlyChange,
                            busy = busy,
                            error = error,
                            offerDeviceFallback = offerDeviceFallback,
                            onDeviceFallback = onDeviceFallback,
                            onCreate = onCreate,
                        )
                    } else {
                        PlaylistEditorPicker(
                            hasSongs = hasSongs,
                            playlists = playlists,
                            busy = busy,
                            error = error,
                            offerDeviceFallback = offerDeviceFallback,
                            onDeviceFallback = { onDeviceFallback(null) },
                            onNew = onNew,
                            onSelect = onSelect,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistEditorPicker(
    hasSongs: Boolean,
    playlists: List<Playlist>,
    busy: Boolean,
    error: String?,
    offerDeviceFallback: Boolean,
    onDeviceFallback: () -> Unit,
    onNew: () -> Unit,
    onSelect: (Playlist) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AmTintedPillButton(
            text = "新建歌单并添加",
            onClick = onNew,
            leadingIcon = AmIcons.Plus,
            enabled = hasSongs && !busy,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        )
        if (busy || error != null || offerDeviceFallback) {
            Box(Modifier.padding(horizontal = 12.dp)) {
                PlaylistEditorStatus(
                    busy = busy,
                    busyLabel = if (hasSongs) "正在保存…" else "正在读取专辑曲目…",
                    error = error,
                    offerDeviceFallback = offerDeviceFallback,
                    onDeviceFallback = onDeviceFallback,
                    retryHint = if (hasSongs && playlists.isNotEmpty()) "再次点选歌单即可重试。" else null,
                )
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (playlists.isEmpty() && !busy && error == null) {
                item {
                    Text(
                        text = "暂无可添加的歌单",
                        color = AmTheme.colors.labelSecondary,
                        style = AmTheme.typography.body,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
            items(playlists, key = { it.id }) { playlist ->
                PlaylistEditorRow(
                    playlist = playlist,
                    enabled = hasSongs && !busy,
                    onClick = { onSelect(playlist) },
                )
            }
        }
    }
}

@Composable
private fun PlaylistEditorCreateForm(
    initialName: String,
    hasSongs: Boolean,
    online: Boolean,
    deviceOnly: Boolean,
    onDeviceOnlyChange: (Boolean) -> Unit,
    busy: Boolean,
    error: String?,
    offerDeviceFallback: Boolean,
    onDeviceFallback: (String) -> Unit,
    onCreate: (String) -> Unit,
) {
    val colors = AmTheme.colors
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
    val keyboard = LocalSoftwareKeyboardController.current
    val trimmedName = name.trim()
    val canSubmit = !busy && trimmedName.isNotEmpty()
    val submit: () -> Unit = {
        if (canSubmit) {
            keyboard?.hide()
            onCreate(trimmedName)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
            singleLine = true,
            label = { Text("歌单名称") },
            textStyle = AmTheme.typography.body,
            shape = AmShapes.SearchField,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
        )
        if (online) {
            Column(Modifier.selectableGroup()) {
                PlaylistVisibilityOption("服务端私有", !deviceOnly, !busy) { onDeviceOnlyChange(false) }
                PlaylistVisibilityOption("仅本设备", deviceOnly, !busy) { onDeviceOnlyChange(true) }
            }
        } else {
            Text("仅本设备", color = colors.labelSecondary, style = AmTheme.typography.caption1)
        }
        PlaylistEditorStatus(
            busy = busy,
            busyLabel = "正在保存…",
            error = error,
            offerDeviceFallback = offerDeviceFallback && trimmedName.isNotEmpty(),
            onDeviceFallback = {
                keyboard?.hide()
                onDeviceFallback(trimmedName)
            },
        )
        AmPillButton(
            text = when {
                error != null && hasSongs -> "重试创建并添加"
                error != null -> "重试创建"
                hasSongs -> "创建并添加"
                else -> "创建"
            },
            onClick = submit,
            enabled = canSubmit,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PlaylistVisibilityOption(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = AmTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = { if (!selected) onClick() },
            )
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, enabled = enabled, onClick = null)
        Text(
            text = label,
            style = AmTheme.typography.body,
            color = if (enabled) colors.labelPrimary else colors.labelTertiary,
        )
    }
}

@Composable
private fun PlaylistEditorStatus(
    busy: Boolean,
    busyLabel: String,
    error: String?,
    offerDeviceFallback: Boolean,
    onDeviceFallback: () -> Unit,
    retryHint: String? = null,
) {
    val colors = AmTheme.colors
    if (busy) {
        Row(
            modifier = Modifier.padding(8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(Modifier.size(18.dp), color = colors.brandPrimary, strokeWidth = 2.dp)
            Text(busyLabel, color = colors.labelSecondary, style = AmTheme.typography.body)
        }
    } else if (error != null || offerDeviceFallback) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (error != null) {
                Text(
                    text = error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = colors.destructive,
                    style = AmTheme.typography.caption1,
                )
            }
            if (offerDeviceFallback) {
                AmTintedPillButton(
                    text = "改存为仅本设备歌单",
                    onClick = onDeviceFallback,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else if (retryHint != null) {
                Text(retryHint, color = colors.labelSecondary, style = AmTheme.typography.caption1)
            }
        }
    }
}

@Composable
private fun PlaylistEditorRow(playlist: Playlist, enabled: Boolean, onClick: () -> Unit) {
    val colors = AmTheme.colors
    LiquidGlassButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shape = AmShapes.SearchField,
        tintColor = colors.surfaceElevated,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
    ) {
        AmCoverArtwork(
            request = playlist.coverArtId?.let {
                SubsonicCoverRequest(playlist.serverId, it, CoverArtTier.THUMBNAIL_240)
            },
            contentDescription = null,
            shape = AmShapes.ArtworkThumb,
            modifier = Modifier.size(44.dp),
            placeholderContent = { PlaylistEditorIcon(AmIcons.MusicNote) },
        )
        Column(modifier = Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(
                text = playlist.name,
                style = AmTheme.typography.body,
                color = if (enabled) colors.labelPrimary else colors.labelTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val trackCount = "${playlist.songCount} 首曲目"
            Text(
                text = if (playlist.isDevicePlaylist) "$trackCount · 仅本设备" else trackCount,
                style = AmTheme.typography.caption1,
                color = colors.labelSecondary,
            )
        }
        PlaylistEditorIcon(AmIcons.ChevronRight)
    }
}

@Composable
private fun PlaylistEditorIcon(icon: ImageVector) {
    Image(
        painter = rememberVectorPainter(icon),
        contentDescription = null,
        colorFilter = ColorFilter.tint(AmTheme.colors.labelTertiary),
        modifier = Modifier.size(18.dp),
    )
}
