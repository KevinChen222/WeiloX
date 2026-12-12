package com.amplayer.navidrome.ui.playlists

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogTextField
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiRadioRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSheet
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSheetContent
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.ui.common.PlaylistCoverArtwork
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.rememberMochiSheetState
import ui.feice.mochi.list.MochiListLeadingStyle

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
    visible: Boolean = true,
    hasCreatedRemotePlaylist: Boolean = false,
) {
    val colors = AmTheme.colors
    val detents = remember { listOf(MochiSheetDetent.Medium, MochiSheetDetent.Large) }
    val sheetState = rememberMochiSheetState(
        detents = detents,
        initial = MochiSheetDetent.Medium,
    )
    LaunchedEffect(visible, sheetState) {
        if (visible) {
            if (!sheetState.isVisible) {
                sheetState.show()
            }
        } else if (sheetState.isVisible) {
            sheetState.hide()
        }
    }
    LaunchedEffect(visible, busy, sheetState.isVisible) {
        if (visible && busy && !sheetState.isVisible) {
            sheetState.show()
        }
    }

    WeiloMochiSheet(
        state = sheetState,
        onDismissRequest = { if (!busy) onDismiss() },
        title = if (creating) {
            stringResource(R.string.playlist_dialog_title_create)
        } else {
            stringResource(R.string.playlist_dialog_title_add)
        },
        actions = {
            WeiloMochiButton(
                onClick = onDismiss,
                enabled = !busy,
                style = MochiButtonStyle.Text,
                minHeight = 36.dp,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                yieldToScroll = true,
            ) {
                Text(
                    text = stringResource(R.string.playlist_dialog_cancel),
                    style = AmTheme.typography.subhead,
                    color = if (busy) colors.labelTertiary else colors.labelSecondary,
                )
            }
        },
    ) {
        WeiloMochiSheetContent(
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (creating) {
                PlaylistEditorCreateForm(
                    initialName = initialName,
                    hasSongs = hasSongs,
                    hasCreatedRemotePlaylist = hasCreatedRemotePlaylist,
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
    val colors = AmTheme.colors
    WeiloMochiButton(
        onClick = onNew,
        enabled = hasSongs && !busy,
        style = MochiButtonStyle.Tonal,
        yieldToScroll = true,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Image(
            painter = rememberVectorPainter(AmIcons.Plus),
            contentDescription = null,
            colorFilter = ColorFilter.tint(
                if (hasSongs && !busy) colors.brandText else colors.labelTertiary,
            ),
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = stringResource(R.string.playlist_dialog_new_and_add),
            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
            color = if (hasSongs && !busy) colors.brandText else colors.labelTertiary,
        )
    }
    if (busy || error != null || offerDeviceFallback) {
        PlaylistEditorStatus(
            busy = busy,
            busyLabel = if (hasSongs) {
                stringResource(R.string.playlist_dialog_saving)
            } else {
                stringResource(R.string.playlist_dialog_loading_album_tracks)
            },
            error = error,
            offerDeviceFallback = offerDeviceFallback,
            onDeviceFallback = onDeviceFallback,
            retryHint = if (hasSongs && playlists.isNotEmpty()) {
                stringResource(R.string.playlist_dialog_retry_hint)
            } else {
                null
            },
        )
    }
    if (playlists.isEmpty() && !busy && error == null) {
        Text(
            text = stringResource(R.string.playlist_dialog_empty_playlists),
            color = colors.labelSecondary,
            style = AmTheme.typography.body,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
        )
    } else if (playlists.isNotEmpty()) {
        WeiloMochiListCard(animateHeight = false) {
            playlists.forEach { playlist ->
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
    hasCreatedRemotePlaylist: Boolean,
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

    WeiloMochiDialogTextField(
        value = name,
        onValueChange = { name = it },
        modifier = Modifier.fillMaxWidth(),
        label = stringResource(R.string.playlist_dialog_name_label),
        placeholder = stringResource(R.string.playlist_dialog_name_placeholder),
        enabled = !busy && !hasCreatedRemotePlaylist,
        singleLine = true,
        applyDialogOutset = false,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }),
    )
    val deviceOnlyLabel = stringResource(R.string.playlist_scope_device_only)
    if (online) {
        WeiloMochiListCard(
            animateHeight = false,
            modifier = Modifier.selectableGroup(),
        ) {
            PlaylistVisibilityOption(
                stringResource(R.string.playlist_scope_server_private),
                !deviceOnly,
                !busy,
            ) { onDeviceOnlyChange(false) }
            PlaylistVisibilityOption(deviceOnlyLabel, deviceOnly, !busy) { onDeviceOnlyChange(true) }
        }
    } else {
        Text(
            text = deviceOnlyLabel,
            color = colors.labelSecondary,
            style = AmTheme.typography.caption1,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
    PlaylistEditorStatus(
        busy = busy,
        busyLabel = stringResource(R.string.playlist_dialog_saving),
        error = error,
        offerDeviceFallback = offerDeviceFallback && trimmedName.isNotEmpty(),
        onDeviceFallback = {
            keyboard?.hide()
            onDeviceFallback(trimmedName)
        },
    )
    WeiloMochiButton(
        onClick = submit,
        enabled = canSubmit,
        style = MochiButtonStyle.Filled,
        yieldToScroll = true,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = when {
                hasCreatedRemotePlaylist && hasSongs && !deviceOnly ->
                    stringResource(R.string.playlist_dialog_retry_add_songs)
                error != null && hasSongs ->
                    stringResource(R.string.playlist_dialog_retry_create_and_add)
                error != null ->
                    stringResource(R.string.playlist_dialog_retry_create)
                hasSongs ->
                    stringResource(R.string.playlist_dialog_create_and_add)
                else ->
                    stringResource(R.string.playlist_dialog_create)
            },
            style = AmTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onBrandPrimary,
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
    WeiloMochiRadioRow(
        selected = selected,
        onClick = { if (!selected) onClick() },
        title = label,
        enabled = enabled,
    )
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
    val fallbackLabel = stringResource(R.string.playlist_dialog_save_device_fallback)
    if (busy) {
        Row(
            modifier = Modifier.padding(vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WeiloMochiActivityIndicator(size = 18.dp, color = colors.brandPrimary)
            Text(busyLabel, color = colors.labelSecondary, style = AmTheme.typography.body)
        }
    } else if (error != null || offerDeviceFallback) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (error != null) {
                WeiloMochiTipBanner(
                    title = error,
                    message = if (!offerDeviceFallback) retryHint else null,
                    tone = WeiloTipBannerTone.Error,
                    actionLabel = if (offerDeviceFallback) fallbackLabel else null,
                    onAction = if (offerDeviceFallback) onDeviceFallback else null,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            } else if (offerDeviceFallback) {
                WeiloMochiButton(
                    onClick = onDeviceFallback,
                    style = MochiButtonStyle.Tonal,
                    yieldToScroll = true,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = fallbackLabel,
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.brandText,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaylistEditorRow(playlist: Playlist, enabled: Boolean, onClick: () -> Unit) {
    val trackCount = stringResource(R.string.playlist_track_count, playlist.songCount)
    val subtitle = if (playlist.isDevicePlaylist) {
        stringResource(R.string.playlist_track_count_device, trackCount)
    } else {
        trackCount
    }
    WeiloMochiListRow(
        title = playlist.name,
        subtitle = subtitle,
        chevron = true,
        enabled = enabled,
        leadingStyle = MochiListLeadingStyle.Symbol,
        leading = {
            PlaylistCoverArtwork(
                playlist = playlist,
                tier = CoverArtTier.THUMBNAIL_240,
                contentDescription = null,
                shape = AmShapes.ArtworkThumb,
                modifier = Modifier.size(36.dp),
                placeholderContent = { PlaylistEditorIcon(AmIcons.MusicNote) },
            )
        },
        onClick = onClick,
    )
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
