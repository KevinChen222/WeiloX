package com.amplayer.navidrome.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import kotlin.math.abs

internal enum class NowPlayingSubView {
    CONTROLS,
    QUEUE,
    LYRICS,
}

internal fun NowPlayingSubView.toDetailPanel(): NowPlayingDetailSwitchMath.Panel =
    if (this == NowPlayingSubView.QUEUE) {
        NowPlayingDetailSwitchMath.Panel.QUEUE
    } else {
        NowPlayingDetailSwitchMath.Panel.LYRICS
    }

internal const val SUBVIEW_TRANSITION_SETTLE_TOLERANCE: Float = 0.005f

internal data class NowPlayingSubViewTransitionSnapshot(
    val isWideLayout: Boolean,
    val detailProgress: Float,
    val isDetailRunning: Boolean,
    val detailPanelProgress: Float,
    val isDetailPanelRunning: Boolean,
    val widePanelProgress: Float,
    val isWidePanelRunning: Boolean,
)

internal fun isSubViewTransitionInProgress(
    subView: NowPlayingSubView,
    activeDetailSubView: NowPlayingSubView,
    wideRightPanel: NowPlayingSubView,
    snapshot: NowPlayingSubViewTransitionSnapshot,
): Boolean {
    if (snapshot.isWideLayout) {
        val wideTarget = NowPlayingDetailSwitchMath.targetProgressFor(wideRightPanel.toDetailPanel())
        val wideP = if (snapshot.widePanelProgress.isFinite()) snapshot.widePanelProgress else wideTarget
        return snapshot.isWidePanelRunning || abs(wideP - wideTarget) > SUBVIEW_TRANSITION_SETTLE_TOLERANCE
    }
    val detailTarget = if (subView == NowPlayingSubView.CONTROLS) 0f else 1f
    val detailP = if (snapshot.detailProgress.isFinite()) snapshot.detailProgress else detailTarget
    if (snapshot.isDetailRunning || abs(detailP - detailTarget) > SUBVIEW_TRANSITION_SETTLE_TOLERANCE) {
        return true
    }
    if (subView != NowPlayingSubView.CONTROLS) {
        val panelTarget = NowPlayingDetailSwitchMath.targetProgressFor(activeDetailSubView.toDetailPanel())
        val panelP = if (snapshot.detailPanelProgress.isFinite()) snapshot.detailPanelProgress else panelTarget
        if (snapshot.isDetailPanelRunning || abs(panelP - panelTarget) > SUBVIEW_TRANSITION_SETTLE_TOLERANCE) {
            return true
        }
    }
    return false
}

@Stable
internal class NowPlayingUiController(
    initialSubView: NowPlayingSubView = NowPlayingSubView.CONTROLS,
    initialLastDetailSubView: NowPlayingSubView = NowPlayingSubView.QUEUE,
    initialWideRightPanel: NowPlayingSubView = NowPlayingSubView.QUEUE,
    initialShowHistorySection: Boolean = false,
) {
    var subView: NowPlayingSubView by mutableStateOf(initialSubView)
        private set

    var lastDetailSubView: NowPlayingSubView by mutableStateOf(initialLastDetailSubView)
        private set

    var wideRightPanel: NowPlayingSubView by mutableStateOf(initialWideRightPanel)
        private set

    var showHistorySection: Boolean by mutableStateOf(initialShowHistorySection)
    var showQualityDialog: Boolean by mutableStateOf(false)
    var showArtworkViewer: Boolean by mutableStateOf(false)
    var showRatingPopover: Boolean by mutableStateOf(false)
    var showExtrasSheet: Boolean by mutableStateOf(false)
    var showHifiDspSheet: Boolean by mutableStateOf(false)
    var showGoToSheet: Boolean by mutableStateOf(false)
    var isNavigatingGoToCollapse: Boolean by mutableStateOf(false)
    var goToOpenedFromCompactHeader: Boolean by mutableStateOf(false)
    var shareSheetInitialLine: Int? by mutableStateOf(null)
    var showLyricsShareSheet: Boolean by mutableStateOf(false)
    var showLyricsControlsSheet: Boolean by mutableStateOf(false)

    var isQualityOverlayMounted: Boolean by mutableStateOf(false)
    var isRatingOverlayMounted: Boolean by mutableStateOf(false)
    var isExtrasOverlayMounted: Boolean by mutableStateOf(false)
    var isHifiDspOverlayMounted: Boolean by mutableStateOf(false)
    var isShareOverlayMounted: Boolean by mutableStateOf(false)
    var isLyricsControlsOverlayMounted: Boolean by mutableStateOf(false)
    var isLyricsControlsShown: Boolean by mutableStateOf(true)

    @Volatile
    internal var lyricsControlsWakeHandler: (() -> Unit)? = null

    @Volatile
    internal var subViewTransitionProbe: (() -> NowPlayingSubViewTransitionSnapshot)? = null

    private var trackedSongKey: String? = null
    private var hasTrackedSongKey: Boolean = false

    val activeDetailSubView: NowPlayingSubView
        get() = if (subView != NowPlayingSubView.CONTROLS) subView else lastDetailSubView

    val isSubViewTransitioning: Boolean
        get() {
            val snapshot = subViewTransitionProbe?.invoke() ?: return false
            return isSubViewTransitionInProgress(
                subView = subView,
                activeDetailSubView = activeDetailSubView,
                wideRightPanel = wideRightPanel,
                snapshot = snapshot,
            )
        }

    fun wakeLyricsControls() {
        lyricsControlsWakeHandler?.invoke()
    }

    val hasAnyModalOverlayOpen: Boolean
        get() = (showGoToSheet && !isNavigatingGoToCollapse) ||
            showQualityDialog ||
            showRatingPopover ||
            showExtrasSheet ||
            showHifiDspSheet ||
            showLyricsShareSheet ||
            showLyricsControlsSheet ||
            showArtworkViewer

    val isAnchoredOverlayMounted: Boolean
        get() = isQualityOverlayMounted ||
            isRatingOverlayMounted ||
            isExtrasOverlayMounted ||
            isHifiDspOverlayMounted

    fun isLyricsMode(isWideLayout: Boolean): Boolean = if (isWideLayout) {
        wideRightPanel == NowPlayingSubView.LYRICS
    } else {
        subView == NowPlayingSubView.LYRICS
    }

    fun openSubView(target: NowPlayingSubView) {
        subView = target
        if (target != NowPlayingSubView.CONTROLS) {
            lastDetailSubView = target
            wideRightPanel = target
        }
    }

    fun selectWideRightPanel(panel: NowPlayingSubView) {
        val resolved = if (panel == NowPlayingSubView.CONTROLS) NowPlayingSubView.QUEUE else panel
        wideRightPanel = resolved
        lastDetailSubView = resolved
    }

    fun openLyrics() {
        openSubView(NowPlayingSubView.LYRICS)
    }

    fun closeLyrics() {
        if (subView == NowPlayingSubView.LYRICS) {
            subView = NowPlayingSubView.CONTROLS
        }
        if (wideRightPanel == NowPlayingSubView.LYRICS) {
            wideRightPanel = NowPlayingSubView.QUEUE
        }
        showLyricsControlsSheet = false
    }

    fun openQueue() {
        subView = NowPlayingSubView.QUEUE
        lastDetailSubView = NowPlayingSubView.QUEUE
        wideRightPanel = NowPlayingSubView.QUEUE
    }

    fun openControls() {
        subView = NowPlayingSubView.CONTROLS
    }

    fun toggleHistorySection() {
        showHistorySection = !showHistorySection
    }

    fun openQualityDialog() {
        showQualityDialog = true
    }

    fun dismissQualityDialog() {
        showQualityDialog = false
    }

    fun openArtworkViewer() {
        showArtworkViewer = true
    }

    fun dismissArtworkViewer() {
        showArtworkViewer = false
    }

    fun openRatingPopover() {
        showRatingPopover = true
    }

    fun dismissRatingPopover() {
        showRatingPopover = false
    }

    fun openExtrasSheet() {
        showExtrasSheet = true
    }

    fun dismissExtrasSheet() {
        showExtrasSheet = false
    }

    fun openHifiDspSheet() {
        showHifiDspSheet = true
    }

    fun dismissHifiDspSheet() {
        showHifiDspSheet = false
    }

    fun openGoToSheet(fromCompactHeader: Boolean = false) {
        goToOpenedFromCompactHeader = fromCompactHeader
        showGoToSheet = true
    }

    fun dismissGoToSheet() {
        showGoToSheet = false
        isNavigatingGoToCollapse = false
    }

    fun openLyricsShareSheet(initialLineIndex: Int? = null) {
        shareSheetInitialLine = initialLineIndex
        showLyricsShareSheet = true
    }

    fun dismissLyricsShareSheet() {
        showLyricsShareSheet = false
    }

    fun openLyricsControlsSheet() {
        showLyricsControlsSheet = true
    }

    fun dismissLyricsControlsSheet() {
        showLyricsControlsSheet = false
    }

    fun dismissSubOverlays() {
        showQualityDialog = false
        showRatingPopover = false
        showArtworkViewer = false
        showExtrasSheet = false
        showHifiDspSheet = false
        showGoToSheet = false
        showLyricsShareSheet = false
        showLyricsControlsSheet = false
        isNavigatingGoToCollapse = false
    }

    // Track-scoped modals dismiss when playback advances to a different song without clearing
    // overlays opened before initial composition.
    fun syncSongKey(songKey: String?) {
        if (hasTrackedSongKey && trackedSongKey != songKey) {
            showQualityDialog = false
            showArtworkViewer = false
            showRatingPopover = false
        }
        trackedSongKey = songKey
        hasTrackedSongKey = true
    }

    companion object {
        val Saver: Saver<NowPlayingUiController, Any> = listSaver(
            save = { controller ->
                listOf(
                    controller.subView.name,
                    controller.lastDetailSubView.name,
                    controller.wideRightPanel.name,
                    controller.showHistorySection,
                    controller.showExtrasSheet,
                    controller.showHifiDspSheet,
                    controller.showGoToSheet,
                    controller.goToOpenedFromCompactHeader,
                    controller.showLyricsShareSheet,
                    controller.showLyricsControlsSheet,
                )
            },
            restore = { saved ->
                val sub = NowPlayingSubView.entries.firstOrNull { it.name == saved[0] }
                    ?: NowPlayingSubView.CONTROLS
                val lastDetail = NowPlayingSubView.entries.firstOrNull { it.name == saved[1] }
                    ?: NowPlayingSubView.QUEUE
                val widePanel = NowPlayingSubView.entries.firstOrNull { it.name == saved[2] }
                    ?: NowPlayingSubView.QUEUE
                NowPlayingUiController(
                    initialSubView = sub,
                    initialLastDetailSubView = lastDetail,
                    initialWideRightPanel = widePanel,
                    initialShowHistorySection = saved[3] as Boolean,
                ).apply {
                    showExtrasSheet = saved[4] as Boolean
                    showHifiDspSheet = saved[5] as Boolean
                    showGoToSheet = saved[6] as Boolean
                    goToOpenedFromCompactHeader = saved[7] as Boolean
                    showLyricsShareSheet = saved[8] as Boolean
                    showLyricsControlsSheet = saved[9] as Boolean
                }
            },
        )
    }
}

@Composable
internal fun rememberNowPlayingUiController(): NowPlayingUiController =
    rememberSaveable(saver = NowPlayingUiController.Saver) { NowPlayingUiController() }

internal val LocalNowPlayingUiController = staticCompositionLocalOf<NowPlayingUiController?> { null }

/**
 * Synchronously tears down any active or collapsing floating context menu before presenting
 * [com.amplayer.navidrome.core.lyrics.ui.LyricsControlsSheet] so the DecorView-hosted menu overlay
 * never occludes the sheet's top-right controls during open handoff.
 */
internal fun handoffContextMenuToLyricsControlsSheet(
    contextMenu: AmContextMenuState?,
    onLyricsControlsInteraction: () -> Unit,
    onOpenLyricsControlsSheet: () -> Unit,
) {
    contextMenu?.dismissImmediately()
    onLyricsControlsInteraction()
    onOpenLyricsControlsSheet()
}

internal fun shouldDismissContextMenuForLyricsControlsSheet(
    showLyricsControlsSheet: Boolean,
    isContextMenuOverlayActive: Boolean,
): Boolean = showLyricsControlsSheet && isContextMenuOverlayActive
