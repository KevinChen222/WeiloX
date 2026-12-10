package com.amplayer.navidrome.core.contextmenu

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.jelly.JellyOverlayTransition
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuVerticalPreference
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * Controller for presenting and dismissing the global iOS 26 Liquid Glass context menu.
 */
@Stable
class AmContextMenuState {
    var currentRequest: AmContextMenuRequest? by mutableStateOf(null)
        private set

    var isOverlayMounted: Boolean by mutableStateOf(false)
        private set

    var immediateDismissEpoch: Long by mutableLongStateOf(0L)
        private set

    val isVisible: Boolean
        get() = currentRequest != null

    /**
     * True from [show] until the menu overlay has completely finished collapsing (or has been
     * torn down via [dismissImmediately]). Keep menu-scoped [LiquidBackdrop] sources enabled
     * while this is `true` so normal absorb-back dismissals never lose backdrop refraction mid-close.
     */
    val isOverlayActive: Boolean
        get() = currentRequest != null || isOverlayMounted

    fun show(
        header: AmContextMenuHeader? = null,
        promptTitle: String? = null,
        actions: ImmutableList<AmContextMenuAction>,
        anchorYFraction: Float = 0.45f,
        quickActions: ImmutableList<AmContextMenuAction> = persistentListOf(),
        isDarkSurface: Boolean? = null,
        ambientPalette: ArtworkPalette? = null,
        anchorBoundsInRoot: Rect? = null,
        anchorId: String? = null,
        backdrop: LiquidBackdrop? = null,
        transition: JellyOverlayTransition? = null,
        preferredWidthDp: Float = AM_CONTEXT_MENU_WIDTH_DP,
        cornerRadiusDp: Float = AM_CONTEXT_MENU_CORNER_RADIUS_DP,
        anchorGapDp: Float = 0f,
        verticalPreference: LiquidMenuVerticalPreference = LiquidMenuVerticalPreference.PREFER_BELOW,
        hideTriggerSource: Boolean = true,
        panelTestTag: String? = null,
        albumPreview: AmContextMenuAlbumPreview? = null,
        onAction: (AmContextMenuAction) -> Unit,
    ) {
        currentRequest = AmContextMenuRequest(
            header = header,
            promptTitle = promptTitle,
            actions = actions,
            quickActions = quickActions,
            anchorYFraction = anchorYFraction.coerceIn(0.05f, 0.95f),
            anchorBoundsInRoot = anchorBoundsInRoot,
            anchorId = anchorId,
            isDarkSurface = isDarkSurface,
            ambientPalette = ambientPalette,
            backdrop = backdrop,
            transition = transition,
            preferredWidthDp = preferredWidthDp,
            cornerRadiusDp = cornerRadiusDp,
            anchorGapDp = anchorGapDp,
            verticalPreference = verticalPreference,
            hideTriggerSource = hideTriggerSource,
            panelTestTag = panelTestTag,
            albumPreview = albumPreview,
            onAction = onAction,
        )
        isOverlayMounted = true
    }

    fun dismiss() {
        currentRequest = null
    }

    /**
     * Immediately dismisses and tears down any open or collapsing menu overlay without playing
     * the anchor absorb-back animation. Use when the menu's host surface (such as the Now Playing
     * sheet) is collapsing or navigating away so no orphaned droplet/capsule flashes at stale
     * anchor coordinates.
     */
    fun dismissImmediately() {
        if (!isOverlayActive) return
        currentRequest = null
        isOverlayMounted = false
        immediateDismissEpoch += 1L
    }

    internal fun updateOverlayMounted(mounted: Boolean) {
        isOverlayMounted = mounted
    }
}

val LocalAmContextMenuState: ProvidableCompositionLocal<AmContextMenuState?> =
    compositionLocalOf { null }

@Composable
fun rememberAmContextMenuState(): AmContextMenuState = remember { AmContextMenuState() }
