package com.amplayer.navidrome.ui.playlists

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogTextField
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSheet
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSheetContent
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.ui.common.PlaylistCoverArtwork
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiSheetHeader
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
    isLoadingPlaylists: Boolean = false,
    playlistsLoadError: String? = null,
    onRetryLoadPlaylists: () -> Unit = {},
    onSelectMultiple: (List<Playlist>) -> Unit = { selected -> selected.firstOrNull()?.let(onSelect) },
    onApplyMultiSelect: ((Set<String>) -> Unit)? = null,
    containingPlaylistIds: Set<String> = emptySet(),
    failedBatchPlaylistIds: Set<String> = emptySet(),
    failedBatchSelectedIds: Set<String>? = null,
) {
    val colors = AmTheme.colors
    val sheetScrimColor = resolvePlaylistEditorSheetScrimColor(colors.isDark, colors.bgGroupedPrimary)
    if (visible) {
        RegisterAutomationOverlay(
            overlayId = "playlist.editor.sheet",
            occludedTargetPrefix = "*",
            onBack = { if (!busy) onDismiss() },
            allowedTargetPrefixes = listOf("playlist.editor."),
        )
    }
    var multiSelectMode by remember { mutableStateOf(false) }
    var selectedPlaylistIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var userToggledPlaylistIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    LaunchedEffect(visible, creating) {
        if (!visible || creating) {
            multiSelectMode = false
            selectedPlaylistIds = emptySet()
            userToggledPlaylistIds = emptySet()
        }
    }
    LaunchedEffect(playlists) {
        if (selectedPlaylistIds.isNotEmpty()) {
            val validIds = playlists.mapTo(HashSet(playlists.size)) { it.id }
            val pruned = selectedPlaylistIds.filterTo(LinkedHashSet()) { it in validIds }
            if (pruned.size != selectedPlaylistIds.size) {
                selectedPlaylistIds = pruned
            }
        }
    }
    LaunchedEffect(multiSelectMode, containingPlaylistIds, playlists) {
        if (multiSelectMode) {
            val validIds = playlists.mapTo(HashSet(playlists.size)) { it.id }
            val validContained = containingPlaylistIds.filterTo(LinkedHashSet()) { it in validIds }
            val merged = mergeDiscoveredMultiSelectSelection(
                selectedIds = selectedPlaylistIds,
                discoveredContainedIds = validContained,
                userToggledIds = userToggledPlaylistIds,
            )
            if (merged != selectedPlaylistIds) {
                selectedPlaylistIds = merged
            }
        }
    }
    LaunchedEffect(failedBatchPlaylistIds, failedBatchSelectedIds) {
        if (failedBatchPlaylistIds.isNotEmpty()) {
            multiSelectMode = true
            selectedPlaylistIds = failedBatchSelectedIds ?: failedBatchPlaylistIds
            userToggledPlaylistIds = playlists.mapTo(HashSet(playlists.size)) { it.id }
        }
    }

    val sheetTitle = if (creating) {
        stringResource(R.string.playlist_dialog_title_create)
    } else {
        stringResource(R.string.playlist_dialog_title_add)
    }
    val cancelLabel = stringResource(R.string.playlist_dialog_cancel)
    key(creating) {
        val (detents, initialDetent) = remember(creating) { resolvePlaylistEditorSheetDetents(creating) }
        val sheetState = rememberMochiSheetState(detents = detents, initial = initialDetent)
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
            if (visible && busy && !sheetState.isVisible) sheetState.show()
        }

        WeiloMochiSheet(
            state = sheetState,
            onDismissRequest = { if (!busy) onDismiss() },
            modifier = Modifier.automationTarget(
                id = "playlist.editor.sheet",
                type = AutomationTargetType.DIALOG,
                label = sheetTitle,
                interactive = false,
            ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(sheetScrimColor),
            ) {
                MochiSheetHeader(
                    title = sheetTitle,
                    navigationIcon = if (!creating && hasSongs && playlists.isNotEmpty()) {
                        {
                            WeiloMochiButton(
                                onClick = {
                                    val enteringMultiSelect = !multiSelectMode
                                    multiSelectMode = enteringMultiSelect
                                    if (enteringMultiSelect) {
                                        val validIds = playlists.mapTo(HashSet(playlists.size)) { it.id }
                                        selectedPlaylistIds = containingPlaylistIds.filterTo(LinkedHashSet()) { it in validIds }
                                        userToggledPlaylistIds = emptySet()
                                    } else {
                                        selectedPlaylistIds = emptySet()
                                        userToggledPlaylistIds = emptySet()
                                    }
                                },
                                enabled = !busy,
                                style = MochiButtonStyle.Text,
                                minHeight = 36.dp,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                yieldToScroll = true,
                            ) {
                                Text(
                                    text = if (multiSelectMode) {
                                        stringResource(R.string.playlist_dialog_single_select)
                                    } else {
                                        stringResource(R.string.playlist_dialog_multi_select)
                                    },
                                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                                    color = if (busy) colors.labelTertiary else colors.brandText,
                                )
                            }
                        }
                    } else {
                        null
                    },
                    actions = {
                        WeiloMochiButton(
                            onClick = onDismiss,
                            enabled = !busy,
                            style = MochiButtonStyle.Text,
                            minHeight = 36.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            yieldToScroll = true,
                            modifier = Modifier.automationTarget(
                                id = "playlist.editor.cancel",
                                type = AutomationTargetType.BUTTON,
                                label = cancelLabel,
                                enabled = !busy,
                                onClick = onDismiss,
                            ),
                        ) {
                            Text(
                                text = cancelLabel,
                                style = AmTheme.typography.subhead,
                                color = if (busy) colors.labelTertiary else colors.labelSecondary,
                            )
                        }
                    },
                )
                WeiloMochiSheetContent(
                    modifier = Modifier.fillMaxWidth(),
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
                            containingPlaylistIds = containingPlaylistIds,
                            isLoadingPlaylists = isLoadingPlaylists,
                            playlistsLoadError = playlistsLoadError,
                            onRetryLoadPlaylists = onRetryLoadPlaylists,
                            multiSelectMode = multiSelectMode,
                            selectedPlaylistIds = selectedPlaylistIds,
                            onToggleSelection = { playlist ->
                                userToggledPlaylistIds = userToggledPlaylistIds + playlist.id
                                selectedPlaylistIds = if (playlist.id in selectedPlaylistIds) {
                                    selectedPlaylistIds - playlist.id
                                } else {
                                    selectedPlaylistIds + playlist.id
                                }
                            },
                            onConfirmMultiSelect = {
                                if (onApplyMultiSelect != null) {
                                    onApplyMultiSelect(selectedPlaylistIds)
                                } else {
                                    val targets = playlists.filter { it.id in selectedPlaylistIds }
                                    if (targets.isNotEmpty()) {
                                        onSelectMultiple(targets)
                                    }
                                }
                            },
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
    containingPlaylistIds: Set<String>,
    isLoadingPlaylists: Boolean,
    playlistsLoadError: String?,
    onRetryLoadPlaylists: () -> Unit,
    multiSelectMode: Boolean,
    selectedPlaylistIds: Set<String>,
    onToggleSelection: (Playlist) -> Unit,
    onConfirmMultiSelect: () -> Unit,
    busy: Boolean,
    error: String?,
    offerDeviceFallback: Boolean,
    onDeviceFallback: () -> Unit,
    onNew: () -> Unit,
    onSelect: (Playlist) -> Unit,
) {
    val colors = AmTheme.colors
    if (multiSelectMode) {
        val validIds = remember(playlists) { playlists.mapTo(HashSet(playlists.size)) { it.id } }
        val scopedInitial = remember(containingPlaylistIds, validIds) {
            containingPlaylistIds.filterTo(LinkedHashSet()) { it in validIds }
        }
        val scopedSelected = remember(selectedPlaylistIds, validIds) {
            selectedPlaylistIds.filterTo(LinkedHashSet()) { it in validIds }
        }
        val diff = remember(scopedInitial, scopedSelected) {
            computePlaylistMultiSelectDiff(scopedInitial, scopedSelected)
        }
        val addCount = diff.toAddIds.size
        val removeCount = diff.toRemoveIds.size
        val confirmEnabled = hasSongs && !busy && diff.hasChanges
        WeiloMochiButton(
            onClick = onConfirmMultiSelect,
            enabled = confirmEnabled,
            style = MochiButtonStyle.Filled,
            yieldToScroll = true,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = when {
                    addCount > 0 && removeCount > 0 ->
                        stringResource(R.string.playlist_dedup_confirm_save_diff, addCount, removeCount)
                    addCount == 1 && removeCount == 0 ->
                        stringResource(R.string.playlist_dialog_confirm_add_single)
                    addCount > 1 && removeCount == 0 ->
                        stringResource(R.string.playlist_dialog_confirm_add_multiple, addCount)
                    removeCount == 1 && addCount == 0 ->
                        stringResource(R.string.playlist_dedup_confirm_remove_single)
                    removeCount > 1 && addCount == 0 ->
                        stringResource(R.string.playlist_dedup_confirm_remove_multiple, removeCount)
                    scopedInitial.isNotEmpty() ->
                        stringResource(R.string.playlist_dedup_confirm_no_changes)
                    else ->
                        stringResource(R.string.playlist_dialog_select_playlists_prompt)
                },
                style = AmTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onBrandPrimary,
            )
        }
    } else {
        val newAndAddLabel = stringResource(R.string.playlist_dialog_new_and_add)
        WeiloMochiButton(
            onClick = onNew,
            enabled = hasSongs && !busy,
            style = MochiButtonStyle.Tonal,
            yieldToScroll = true,
            modifier = Modifier
                .fillMaxWidth()
                .automationTarget(
                    id = "playlist.editor.new_and_add",
                    type = AutomationTargetType.BUTTON,
                    label = newAndAddLabel,
                    enabled = hasSongs && !busy,
                    onClick = onNew,
                ),
        ) {
            Image(
                painter = rememberVectorPainter(AmIcons.Plus),
                contentDescription = null,
                colorFilter = ColorFilter.tint(
                    if (hasSongs && !busy) colors.brandText else colors.labelTertiary,
                ),
                modifier = Modifier.size(16.dp).clearAndSetSemantics {},
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = newAndAddLabel,
                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                color = if (hasSongs && !busy) colors.brandText else colors.labelTertiary,
            )
        }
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
            retryHint = if (hasSongs && playlists.isNotEmpty() && !multiSelectMode) {
                stringResource(R.string.playlist_dialog_retry_hint)
            } else {
                null
            },
        )
    }
    if (playlists.isEmpty() && isLoadingPlaylists && !busy) {
        Row(
            modifier = Modifier
                .padding(horizontal = 4.dp, vertical = 10.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WeiloMochiActivityIndicator(size = 18.dp, color = colors.brandPrimary)
            Text(
                text = stringResource(R.string.playlist_dialog_loading_playlists),
                color = colors.labelSecondary,
                style = AmTheme.typography.body,
            )
        }
    } else if (playlists.isEmpty() && !busy && playlistsLoadError != null) {
        WeiloMochiTipBanner(
            title = playlistsLoadError,
            tone = WeiloTipBannerTone.Error,
            actionLabel = stringResource(R.string.playlist_dialog_retry_load),
            onAction = onRetryLoadPlaylists,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    } else if (playlists.isEmpty() && !busy && error == null) {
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
                    multiSelectMode = multiSelectMode,
                    selected = playlist.id in selectedPlaylistIds,
                    alreadyContained = playlist.id in containingPlaylistIds,
                    onClick = {
                        if (multiSelectMode) {
                            onToggleSelection(playlist)
                        } else {
                            onSelect(playlist)
                        }
                    },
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

    val nameLabel = stringResource(R.string.playlist_dialog_name_label)
    val createButtonLabel = when {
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
    }

    WeiloMochiDialogTextField(
        value = name,
        onValueChange = { name = it },
        modifier = Modifier
            .fillMaxWidth()
            .automationTarget(
                id = "playlist.editor.name_field",
                type = AutomationTargetType.TEXT_FIELD,
                label = nameLabel,
                value = name,
                enabled = !busy && !hasCreatedRemotePlaylist,
                onInputText = { name = it },
            ),
        label = nameLabel,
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
        modifier = Modifier
            .fillMaxWidth()
            .automationTarget(
                id = "playlist.editor.create",
                type = AutomationTargetType.BUTTON,
                label = createButtonLabel,
                enabled = canSubmit,
                onClick = submit,
            ),
    ) {
        Text(
            text = createButtonLabel,
            style = AmTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onBrandPrimary,
        )
    }
}

@Composable
private fun PlaylistEditorRow(
    playlist: Playlist,
    enabled: Boolean,
    multiSelectMode: Boolean,
    selected: Boolean,
    alreadyContained: Boolean,
    onClick: () -> Unit,
) {
    val colors = AmTheme.colors
    val trackCount = pluralStringResource(R.plurals.playlist_track_count_plural, playlist.songCount, playlist.songCount)
    val baseSubtitle = if (playlist.isDevicePlaylist) {
        stringResource(R.string.playlist_track_count_device, trackCount)
    } else {
        trackCount
    }
    val subtitle = if (alreadyContained) {
        stringResource(R.string.playlist_dedup_subtitle_in_playlist, baseSubtitle)
    } else {
        baseSubtitle
    }
    WeiloMochiListRow(
        title = playlist.name,
        subtitle = subtitle,
        chevron = !multiSelectMode && !alreadyContained,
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
        trailing = when {
            multiSelectMode -> {
                {
                    if (selected) {
                        WeiloMochiIcon(
                            spec = WeiloMochiIcons.CheckmarkCircle,
                            selected = true,
                            tint = colors.brandPrimary,
                            size = 22.dp,
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .border(
                                    width = 1.5.dp,
                                    color = colors.labelTertiary.copy(alpha = 0.55f),
                                    shape = CircleShape,
                                ),
                        )
                    }
                }
            }
            alreadyContained -> {
                {
                    WeiloMochiIcon(
                        spec = WeiloMochiIcons.CheckmarkCircle,
                        selected = true,
                        tint = colors.brandPrimary,
                        size = 20.dp,
                    )
                }
            }
            else -> null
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
        modifier = Modifier.size(18.dp).clearAndSetSemantics {},
    )
}
