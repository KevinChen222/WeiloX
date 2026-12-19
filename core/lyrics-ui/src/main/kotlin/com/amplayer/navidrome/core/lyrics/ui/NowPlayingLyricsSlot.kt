package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Page-level host slot binding [LyricsUiState] directly into [AppleMusicLyricsView] with zero
 * lyric parsing, caching, or physics leaked into `:app`.
 */
@Composable
fun NowPlayingLyricsSlot(
    lyricsState: LyricsUiState,
    isPlaying: Boolean,
    positionProvider: PositionProvider,
    isExpandedLayout: Boolean,
    onSeekTo: (Long) -> Unit,
    onToggleTranslation: () -> Unit,
    onToggleRomanization: () -> Unit,
    onAdjustOffsetMs: (Long) -> Unit,
    onResetOffsetMs: () -> Unit,
    onRetryFetch: () -> Unit,
    onOpenShareSheet: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    showInternalBottomControls: Boolean = true,
    isActive: Boolean = true,
    lyricTopOffset: Dp = 102.dp,
    topFadeHeight: Dp = 68.dp,
    bottomFadeHeight: Dp = 132.dp,
    controlsFadeRange: (viewportHeightPx: Float) -> ClosedFloatingPointRange<Float>? = { null },
    onLowerHalfTap: (() -> Unit)? = null,
    onUserVerticalPreScroll: ((availableY: Float) -> Unit)? = null,
    onActiveLineIndexChanged: ((Int) -> Unit)? = null,
    showFloatingActionButtons: Boolean = !showInternalBottomControls,
    floatingActionBottomPadding: Dp = LyricsFloatingActionMath.FLOATING_DEFAULT_BOTTOM_PADDING_DP.dp,
    floatingActionHorizontalPadding: Dp = LyricsFloatingActionMath.FLOATING_HORIZONTAL_PADDING_DP.dp,
    floatingControlsAlphaProvider: () -> Float = { 1f },
    emptyPlaceholderBottomPadding: Dp = 0.dp,
    preferredHighRefreshRateHz: Float = 120f,
    onHighRefreshMotionChanged: ((Boolean) -> Unit)? = null,
) {
    AppleMusicLyricsView(
        track = lyricsState.track,
        isLoading = lyricsState.isLoading,
        isPlaying = isPlaying,
        positionProvider = positionProvider,
        showTranslation = lyricsState.showTranslation,
        showRomanization = lyricsState.showRomanization,
        inactiveLineBlurEnabled = lyricsState.inactiveLineBlurEnabled,
        keepScreenOn = lyricsState.keepScreenOn,
        userOffsetMs = lyricsState.userOffsetMs,
        onSeekTo = onSeekTo,
        onToggleTranslation = onToggleTranslation,
        onToggleRomanization = onToggleRomanization,
        onAdjustOffsetMs = onAdjustOffsetMs,
        onResetOffsetMs = onResetOffsetMs,
        onOpenShareSheet = onOpenShareSheet,
        onRetryFetch = onRetryFetch,
        isExpandedLayout = isExpandedLayout,
        showInternalBottomControls = showInternalBottomControls,
        isActive = isActive,
        lyricTopOffset = lyricTopOffset,
        topFadeHeight = topFadeHeight,
        bottomFadeHeight = bottomFadeHeight,
        controlsFadeRange = controlsFadeRange,
        onLowerHalfTap = onLowerHalfTap,
        onUserVerticalPreScroll = onUserVerticalPreScroll,
        onActiveLineIndexChanged = onActiveLineIndexChanged,
        showFloatingActionButtons = showFloatingActionButtons,
        floatingActionBottomPadding = floatingActionBottomPadding,
        floatingActionHorizontalPadding = floatingActionHorizontalPadding,
        floatingControlsAlphaProvider = floatingControlsAlphaProvider,
        emptyPlaceholderBottomPadding = emptyPlaceholderBottomPadding,
        preferredHighRefreshRateHz = preferredHighRefreshRateHz,
        onHighRefreshMotionChanged = onHighRefreshMotionChanged,
        modifier = modifier,
    )
}
