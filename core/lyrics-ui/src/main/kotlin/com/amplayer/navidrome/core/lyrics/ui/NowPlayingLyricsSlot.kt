package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Song-scoped layout shaping cache and [TextMeasurer] retained across portrait Lyrics open/close
 * toggles so warm re-opens reuse shaped karaoke/plain layouts without main-thread re-measurement.
 */
@Stable
internal class LyricsSessionLayoutResources(
    val songKey: String?,
    val layoutCache: LyricsLineLayoutCache,
    val textMeasurer: TextMeasurer? = null,
)

internal val LocalLyricsSessionLayoutResources =
    staticCompositionLocalOf<LyricsSessionLayoutResources?> { null }

/**
 * Signals [AppleMusicLyricsView] to defer background offscreen line pre-warming while a portrait
 * sub-view opening spring is still running, avoiding extra text-shaping contention on the opening
 * frames without adding composable parameters to [NowPlayingLyricsSlot] or [AppleMusicLyricsView].
 */
val LocalLyricsDeferBackgroundPrewarm = compositionLocalOf { false }

internal fun canonicalLyricsSessionKey(serverId: String, songId: String): String = "$serverId:$songId"

internal fun resolveReusableSessionLayoutCache(
    sessionResources: LyricsSessionLayoutResources?,
    serverId: String,
    songId: String,
): LyricsLineLayoutCache? = sessionResources
    ?.takeIf { it.songKey == canonicalLyricsSessionKey(serverId, songId) }
    ?.layoutCache

internal fun shouldRunLyricsBackgroundPrewarm(
    viewportWidthPx: Int,
    lineCount: Int,
    isLyricsVisiblyActive: Boolean,
    deferBackgroundPrewarm: Boolean,
): Boolean = viewportWidthPx > 0 && lineCount > 0 && isLyricsVisiblyActive && !deferBackgroundPrewarm

/**
 * Provides a song-scoped [LyricsLineLayoutCache] and [TextMeasurer] above portrait/landscape sub-
 * views so closing and re-opening Lyrics on the same song reuses already-shaped layouts. Cleared
 * automatically when [songKey] changes or the host leaves composition.
 */
@Composable
fun ProvideNowPlayingLyricsSessionCache(
    songKey: String?,
    content: @Composable () -> Unit,
) {
    val textMeasurer = rememberTextMeasurer(cacheSize = 256)
    val layoutCache = remember(songKey) { LyricsLineLayoutCache(maxEntries = 192) }
    val resources = remember(songKey, layoutCache, textMeasurer) {
        LyricsSessionLayoutResources(
            songKey = songKey,
            layoutCache = layoutCache,
            textMeasurer = textMeasurer,
        )
    }
    DisposableEffect(layoutCache) {
        onDispose { layoutCache.clear() }
    }
    CompositionLocalProvider(
        LocalLyricsSessionLayoutResources provides resources,
        content = content,
    )
}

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
