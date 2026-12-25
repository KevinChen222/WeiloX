package com.amplayer.navidrome.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIconSpec
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.basic.Text

@Composable
internal fun LibraryEditToggleButton(
    label: String,
    editMode: Boolean,
    onToggle: () -> Unit,
    horizontalPadding: Dp = 6.dp,
    verticalPadding: Dp = 6.dp,
) {
    val colors = AmTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    Text(
        text = label,
        style = AmTheme.typography.headline,
        color = colors.brandText,
        modifier = Modifier
            .testTag("library_edit_toggle")
            .automationTarget(
                id = "library.edit",
                type = AutomationTargetType.BUTTON,
                label = label,
                selected = editMode,
                onClick = onToggle,
            )
            .clip(AmHardwareShapes.SearchField)
            .weiloTrackRowPressFeedback(
                shape = AmHardwareShapes.SearchField,
                interactionSource = interactionSource,
                tint = colors.brandPrimary,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onToggle,
            )
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
    )
}

@Composable
internal fun LibraryEmptyStatePlaceholder(
    title: String,
    message: String,
    iconSpec: WeiloMochiIconSpec,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    MochiEmptyState(
        title = title,
        message = message,
        icon = {
            WeiloMochiIcon(
                spec = iconSpec,
                selected = false,
                size = 40.dp,
                tint = AmTheme.colors.labelTertiary,
            )
        },
        modifier = modifier
            .padding(top = 24.dp)
            .testTag(testTag),
    )
}

internal fun shouldShowOfflineUncachedTrackToast(
    offlineMode: Boolean,
    isPlayerExpanded: Boolean,
    currentSongServerId: ServerId?,
    errorMessage: String?,
): Boolean = offlineMode &&
    !isPlayerExpanded &&
    currentSongServerId != null &&
    !currentSongServerId.isLocalFolderId &&
    !errorMessage.isNullOrBlank()

@Composable
internal fun OfflinePlaybackErrorNoticeHost(
    libraryBrowseViewModel: LibraryBrowseViewModel,
    isPlayerExpanded: () -> Boolean,
) {
    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current
    LaunchedEffect(libraryBrowseViewModel, context, toastController) {
        var lastShownKey: Pair<String?, String?>? = null
        libraryBrowseViewModel.playbackState.collect { state ->
            val song = state.currentSong
            val err = state.errorMessage
            if (err.isNullOrBlank()) {
                lastShownKey = null
                return@collect
            }
            if (
                shouldShowOfflineUncachedTrackToast(
                    offlineMode = state.offlineMode,
                    isPlayerExpanded = isPlayerExpanded(),
                    currentSongServerId = song?.serverId,
                    errorMessage = err,
                )
            ) {
                val key = song?.id to err
                if (key != lastShownKey) {
                    lastShownKey = key
                    toastController.showError(
                        context.getString(R.string.bm_offline_track_unavailable_toast),
                    )
                }
            }
        }
    }
}
