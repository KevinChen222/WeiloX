package com.amplayer.navidrome.core.lyrics.ui

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.lyrics.physics.LyricsFocusState
import com.amplayer.navidrome.core.lyrics.physics.LyricsOptimisticSeekGuard
import com.amplayer.navidrome.core.lyrics.physics.LyricsPhysicsMath
import com.amplayer.navidrome.core.lyrics.physics.LyricsSmoothPlaybackClock
import com.amplayer.navidrome.core.lyrics.physics.LyricsSweepMath
import com.amplayer.navidrome.core.lyrics.physics.rememberLyricsDepthBlurPool
import com.amplayer.navidrome.core.model.LyricsTrack
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Live Lyrics viewport.
 *
 * - Per-line independent spring vertical placement inside a [LookaheadScope] (`stiffness = 165f`,
 *   `dampingRatio = 0.90f`) with exact `+50ms` per-row top-to-bottom staggered wave delay on
 *   forward auto-advance (capped at 8 rows; cancelled immediately on drag or snap jump).
 * - Density-scaled depth-of-field blur (`0.5px` quantized cache up to `48px` / 96 lazy slots) and
 *   calibrated `BlendMode.Plus` alpha ladder with asymmetric sharpen (`320ms`) / exit (`150ms`)
 *   timing, clearing immediately to `0dp` blur and `0.42f` alpha during manual browsing.
 * - Multi-stop `DstIn` top (`~68dp`) and bottom (`~72dp` controls visible -> `~132dp` fullscreen
 *   focus mode) viewport dissolve without shifting the active lyric vertical anchor.
 */
@Composable
fun AppleMusicLyricsView(
    track: LyricsTrack?,
    isLoading: Boolean,
    isPlaying: Boolean,
    positionProvider: PositionProvider,
    showTranslation: Boolean,
    showRomanization: Boolean,
    userOffsetMs: Long,
    onSeekTo: (Long) -> Unit,
    onToggleTranslation: () -> Unit,
    onToggleRomanization: () -> Unit,
    onAdjustOffsetMs: (Long) -> Unit,
    onResetOffsetMs: () -> Unit,
    onOpenShareSheet: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    onRetryFetch: (() -> Unit)? = null,
    isExpandedLayout: Boolean = false,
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
) {
    val density = LocalDensity.current
    val haptics = rememberAmHaptics()
    val blurPool = rememberLyricsDepthBlurPool()
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    val isStarted = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val isLyricsVisiblyActive = isActive && isStarted
    val animationsDisabled by rememberAnimationsDisabledState()

    val latestPositionProvider by rememberUpdatedState(positionProvider)
    val latestControlsFadeRange by rememberUpdatedState(controlsFadeRange)
    val latestOnLowerHalfTap by rememberUpdatedState(onLowerHalfTap)
    val latestOnUserVerticalPreScroll by rememberUpdatedState(onUserVerticalPreScroll)
    val latestOnActiveLineIndexChanged by rememberUpdatedState(onActiveLineIndexChanged)
    val latestIsActive by rememberUpdatedState(isLyricsVisiblyActive)
    val latestShowFloatingActionButtons by rememberUpdatedState(showFloatingActionButtons)
    val latestFloatingControlsAlphaProvider by rememberUpdatedState(floatingControlsAlphaProvider)
    val floatingButtonsVisibility = remember(track) {
        LyricsFloatingActionMath.resolveButtonsVisibility(track)
    }
    val latestFloatingButtonsVisibility by rememberUpdatedState(floatingButtonsVisibility)

    var viewportBoxCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var translationButtonCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var romanizationButtonCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    LaunchedEffect(floatingButtonsVisibility.showTranslationButton) {
        if (!floatingButtonsVisibility.showTranslationButton) {
            translationButtonCoords = null
        }
    }
    LaunchedEffect(floatingButtonsVisibility.showRomanizationButton) {
        if (!floatingButtonsVisibility.showRomanizationButton) {
            romanizationButtonCoords = null
        }
    }

    // Release cached hardware blur RenderEffects after a 500ms grace delay on close so rapid
    // close/reopen never thrashes while idle memory is reclaimed promptly.
    LaunchedEffect(isLyricsVisiblyActive, blurPool) {
        if (!isLyricsVisiblyActive) {
            delay(LyricsPhysicsMath.LYRICS_BLUR_POOL_CLEANUP_DELAY_MS)
            blurPool.clear()
        }
    }

    DisposableEffect(blurPool) {
        onDispose { blurPool.clear() }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("apple_music_lyrics_view"),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
        if (isLoading && (track == null || track.isEmpty)) {
            LyricsEmptyPlaceholder(
                title = "正在加载歌词…",
                subtitle = null,
                actionLabel = null,
                onAction = null,
                modifier = Modifier.weight(1f),
            )
            return@Column
        }

        if (track == null || track.isEmpty) {
            LyricsEmptyPlaceholder(
                title = "暂无歌词",
                subtitle = "该曲目暂未提供同步或文本歌词",
                actionLabel = if (onRetryFetch != null) "重新获取" else null,
                onAction = onRetryFetch,
                modifier = Modifier.weight(1f),
            )
            return@Column
        }

        val trackKey = "${track.serverId.value}_${track.songId}"
        val smoothClock = remember(trackKey) { LyricsSmoothPlaybackClock() }
        val optimisticSeek = remember(trackKey) { LyricsOptimisticSeekGuard() }
        val latestIsActivelyPlaying by rememberUpdatedState(isPlaying && isLyricsVisiblyActive)
        val smoothedPositionProvider: PositionProvider = remember(trackKey, smoothClock, optimisticSeek) {
            {
                val now = SystemClock.uptimeMillis()
                val wasPreviewActive = optimisticSeek.isPreviewActive
                val raw = latestPositionProvider()
                val effective = optimisticSeek.resolvePosition(raw, now)
                when {
                    optimisticSeek.isPreviewActive -> {
                        smoothClock.rebase(effective, now)
                        effective
                    }
                    wasPreviewActive -> smoothClock.sample(
                        rawPositionMs = effective,
                        isPlaying = latestIsActivelyPlaying,
                        nowMs = now,
                        isSeek = true,
                    )
                    else -> smoothClock.sample(
                        rawPositionMs = effective,
                        isPlaying = latestIsActivelyPlaying,
                        nowMs = now,
                    )
                }
            }
        }
        val initialFocus = remember(trackKey, track.lines) {
            LyricsPhysicsMath.resolveFocusState(
                lines = track.lines,
                positionMs = latestPositionProvider(),
                offsetMs = track.offsetMs,
            )
        }
        val listState = remember(trackKey) {
            LazyListState(firstVisibleItemIndex = initialFocus.firstIndex.coerceAtLeast(0))
        }
        val manualScroll = remember(trackKey) { LyricManualScrollState() }
        val lyricAlpha = remember(trackKey) { Animatable(1f) }
        var placementGeneration by remember(trackKey) { mutableIntStateOf(0) }

        var focusState by remember(trackKey) { mutableStateOf(initialFocus) }
        var scrollAnchorIndex by remember(trackKey) { mutableIntStateOf(initialFocus.firstIndex) }
        val redrawSignalState = remember(trackKey) { mutableLongStateOf(0L) }
        val redrawSignalProvider = remember(redrawSignalState) { { redrawSignalState.longValue } }
        var previousScrollAnchorIndex by remember(trackKey) { mutableIntStateOf(initialFocus.firstIndex) }
        var isForwardWaveCascade by remember(trackKey) { mutableStateOf(false) }

        LaunchedEffect(trackKey, userOffsetMs) {
            smoothClock.reset()
            optimisticSeek.cancel()
        }

        LaunchedEffect(trackKey, focusState.firstIndex) {
            latestOnActiveLineIndexChanged?.invoke(focusState.firstIndex)
        }

        LaunchedEffect(trackKey, scrollAnchorIndex) {
            val nextIndex = scrollAnchorIndex
            val prevIndex = previousScrollAnchorIndex
            previousScrollAnchorIndex = nextIndex
            val isUserManuallyScrolling = manualScroll.isBrowsing || manualScroll.isDragging
            isForwardWaveCascade = track.isSynced &&
                latestIsActive &&
                !isUserManuallyScrolling &&
                !animationsDisabled &&
                prevIndex >= 0 &&
                nextIndex > prevIndex &&
                (nextIndex - prevIndex) <= 2
        }

        // Track drag interactions and coordinate the 5000ms grace timer + fling settle.
        LaunchedEffect(listState, manualScroll, isActive, isStarted) {
            if (!isActive || !isStarted) {
                manualScroll.onHidden()
                return@LaunchedEffect
            }
            try {
                coroutineScope {
                    launch {
                        listState.interactionSource.interactions.collect { interaction ->
                            when (interaction) {
                                is DragInteraction.Start -> {
                                    optimisticSeek.cancel()
                                    manualScroll.onDragStarted()
                                }
                                is DragInteraction.Stop,
                                is DragInteraction.Cancel,
                                -> manualScroll.onDragStopped()
                            }
                        }
                    }
                    manualScroll.followAfterManualScroll {
                        snapshotFlow { listState.isScrollInProgress }.first { !it }
                    }
                }
            } finally {
                manualScroll.onHidden()
            }
        }

        // Poll playback position cleanly with adaptive boundary-aware sleep intervals and zero
        // per-tick Settings Binder IPC.
        LaunchedEffect(track, isPlaying, isStarted, isActive, userOffsetMs, animationsDisabled) {
            fun syncFocus(posMs: Long, forceRedraw: Boolean = false) {
                val resolved = LyricsPhysicsMath.resolveFocusState(
                    lines = track.lines,
                    positionMs = posMs,
                    offsetMs = track.offsetMs,
                )
                if (resolved != focusState) {
                    focusState = resolved
                }
                val resolvedAnchor = LyricsPhysicsMath.resolveScrollAnchorIndex(
                    lines = track.lines,
                    positionMs = posMs,
                    offsetMs = track.offsetMs,
                    isPlaying = isPlaying && !optimisticSeek.isPreviewActive,
                    focusState = resolved,
                )
                if (resolvedAnchor != scrollAnchorIndex) {
                    scrollAnchorIndex = resolvedAnchor
                }
                if (forceRedraw) {
                    redrawSignalState.longValue += 1L
                }
            }

            var lastSampledPosMs = smoothedPositionProvider()
            syncFocus(posMs = lastSampledPosMs, forceRedraw = true)
            if (!track.isSynced || !isStarted || !isActive || animationsDisabled) return@LaunchedEffect

            while (true) {
                val intervalMs = LyricsSweepMath.adaptiveFocusPollDelayMs(
                    lines = track.lines,
                    positionMs = lastSampledPosMs,
                    offsetMs = track.offsetMs,
                    isPlaying = isPlaying,
                )
                delay(intervalMs)
                val posMs = smoothedPositionProvider()
                val positionChangedWhilePaused = !isPlaying && posMs != lastSampledPosMs
                lastSampledPosMs = posMs
                syncFocus(posMs = posMs, forceRedraw = positionChangedWhilePaused)
            }
        }

        val nestedScrollConnection = remember(manualScroll) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (source == NestedScrollSource.UserInput) {
                        val deltaY = available.y
                        if (deltaY != 0f && latestIsActive) {
                            manualScroll.onUserScroll()
                        }
                        latestOnUserVerticalPreScroll?.invoke(deltaY)
                    }
                    return Offset.Zero
                }
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .nestedScroll(nestedScrollConnection),
        ) {
            val viewportMaxHeight = maxHeight
            val viewportHeightPx = with(density) { viewportMaxHeight.toPx() }
            val keepAliveZone = if (animationsDisabled) 0.dp else viewportMaxHeight.coerceAtMost(720.dp)
            val keepAliveZonePx = with(density) { keepAliveZone.roundToPx() }
            val lyricTopOffsetPx = with(density) { lyricTopOffset.roundToPx() }
            val anchorYPx = lyricTopOffsetPx.toFloat()

            var jumpPillBounds by remember { mutableStateOf<Rect?>(null) }

            // Auto-scroll to the active scroll anchor (which may lead vocal start slightly during
            // active playback) using scrollBy (so Lookahead springPlacement animates each line
            // independently) or a quick fade-snap for long jumps.
            // Gated on isLyricsVisiblyActive so outgoing/collapsed/backgrounded panels never run
            // programmatic fade+scroll or prematurely clear returnToPlaybackPending.
            LaunchedEffect(
                isLyricsVisiblyActive,
                scrollAnchorIndex,
                manualScroll.isBrowsing,
                manualScroll.returnToPlaybackPending,
                trackKey,
                keepAliveZonePx,
                lyricTopOffsetPx,
                animationsDisabled,
            ) {
                val targetIndex = scrollAnchorIndex
                if (
                    !shouldRunLyricsAutoScroll(
                        isVisiblyActive = isLyricsVisiblyActive,
                        isSynced = track.isSynced,
                        targetIndex = targetIndex,
                        isBrowsing = manualScroll.isBrowsing,
                    )
                ) {
                    return@LaunchedEffect
                }

                snapshotFlow { !listState.isScrollInProgress }.first { it }
                if (
                    !shouldRunLyricsAutoScroll(
                        isVisiblyActive = latestIsActive,
                        isSynced = track.isSynced,
                        targetIndex = targetIndex,
                        isBrowsing = manualScroll.isBrowsing,
                    )
                ) {
                    return@LaunchedEffect
                }

                val layout = listState.layoutInfo
                val visibleStart = layout.viewportStartOffset + keepAliveZonePx
                val visibleEnd = layout.viewportEndOffset - keepAliveZonePx
                var firstFullIndex: Int? = null
                var firstVisibleIndex: Int? = null
                var fullVisibleCount = 0
                for (item in layout.visibleItemsInfo) {
                    if (item.index >= track.lines.size || item.size <= 0) continue
                    val overlapsVisible = item.offset + item.size > visibleStart && item.offset < visibleEnd
                    if (!overlapsVisible) continue
                    if (firstVisibleIndex == null) firstVisibleIndex = item.index
                    if (item.offset >= visibleStart && item.offset + item.size <= visibleEnd) {
                        if (firstFullIndex == null) firstFullIndex = item.index
                        fullVisibleCount++
                    }
                }
                val referenceIndex = firstFullIndex ?: firstVisibleIndex
                val shouldSnap = animationsDisabled ||
                    referenceIndex == null ||
                    LyricsPhysicsMath.shouldSnapScroll(
                        fromIndex = referenceIndex,
                        toIndex = targetIndex,
                        visibleLineCount = fullVisibleCount.coerceAtLeast(1),
                    )

                val positioned = runInterruptibleLyricJump(
                    restoreVisibility = { lyricAlpha.snapTo(1f) },
                ) {
                    if (shouldSnap && !animationsDisabled && lyricAlpha.value > 0f) {
                        lyricAlpha.animateTo(0f, tween(SNAP_FADE_OUT_MS))
                    }
                    if (!latestIsActive || manualScroll.isBrowsing || listState.isScrollInProgress) {
                        return@runInterruptibleLyricJump false
                    }
                    if (shouldSnap) {
                        listState.scrollToItem(index = targetIndex, scrollOffset = 0)
                        placementGeneration += 1
                    } else {
                        val currentLayout = listState.layoutInfo
                        val targetItem = currentLayout.visibleItemsInfo.firstOrNull { it.index == targetIndex }
                        if (targetItem != null) {
                            val anchor = currentLayout.viewportStartOffset + lyricTopOffsetPx + keepAliveZonePx
                            val delta = (targetItem.offset - anchor).toFloat()
                            if (abs(delta) > 0.5f) {
                                listState.scrollBy(delta)
                            }
                        } else {
                            listState.scrollToItem(index = targetIndex, scrollOffset = 0)
                            placementGeneration += 1
                        }
                    }
                    true
                }

                if (positioned) {
                    manualScroll.onPlaybackPositioned()
                    if (lyricAlpha.value < 1f) {
                        withFrameNanos { }
                        if (animationsDisabled) {
                            lyricAlpha.snapTo(1f)
                        } else {
                            lyricAlpha.animateTo(1f, tween(SNAP_FADE_IN_MS))
                        }
                    }
                }
            }

            val manualPreviewIndex by remember(track, anchorYPx) {
                derivedStateOf {
                    val items = listState.layoutInfo.visibleItemsInfo
                    if (items.isEmpty()) return@derivedStateOf -1
                    val targetOffset = listState.layoutInfo.viewportStartOffset + lyricTopOffsetPx + keepAliveZonePx
                    items
                        .filter { it.index in track.lines.indices }
                        .minByOrNull { info -> abs((info.offset + info.size * 0.5f) - targetOffset) }
                        ?.index ?: -1
                }
            }

            LaunchedEffect(manualPreviewIndex, manualScroll.isBrowsing) {
                if (manualScroll.isBrowsing && manualPreviewIndex >= 0) {
                    haptics.tick()
                }
            }

            val lowerHalfTapModifier = if (onLowerHalfTap != null) {
                Modifier.pointerInput(Unit) {
                    val pillSlopPx = 12.dp.toPx()
                    val floatingButtonSlopPx = LyricsFloatingActionMath.TAP_EXCLUSION_SLOP_DP.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(
                            requireUnconsumed = false,
                            pass = PointerEventPass.Initial,
                        )
                        val isLowerHalf = down.position.y >= size.height / 2f
                        val inJumpPill = jumpPillBounds?.inflate(pillSlopPx)?.contains(down.position) == true
                        val currentVisibility = latestFloatingButtonsVisibility
                        val inFloatingButtons = latestShowFloatingActionButtons &&
                            currentVisibility.hasAnyButton &&
                            LyricsFloatingActionMath.isPointInsideFloatingButtons(
                                point = down.position,
                                alpha = latestFloatingControlsAlphaProvider(),
                                translationBounds = if (currentVisibility.showTranslationButton) {
                                    resolveBoundsInAnchor(viewportBoxCoords, translationButtonCoords)
                                } else {
                                    null
                                },
                                romanizationBounds = if (currentVisibility.showRomanizationButton) {
                                    resolveBoundsInAnchor(viewportBoxCoords, romanizationButtonCoords)
                                } else {
                                    null
                                },
                                slopPx = floatingButtonSlopPx,
                            )
                        var moved = false
                        var released = false
                        var pressed = true
                        while (pressed && !released) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                moved = true
                            }
                            if (change.changedToUpIgnoreConsumed()) {
                                released = true
                                if (isLowerHalf && !moved && !inJumpPill && !inFloatingButtons) {
                                    change.consume()
                                    latestOnLowerHalfTap?.invoke()
                                }
                            }
                            pressed = event.changes.any { it.pressed }
                        }
                    }
                }
            } else {
                Modifier
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
                    .onGloballyPositioned { coords ->
                        viewportBoxCoords = coords
                    }
                    .then(lowerHalfTapModifier),
            ) {
                LookaheadScope {
                    val isSnapMode = animationsDisabled ||
                        manualScroll.isDragging ||
                        (manualScroll.isBrowsing && listState.isScrollInProgress)
                    val adaptiveStiffness = remember(track, scrollAnchorIndex) {
                        if (!track.isSynced) {
                            LyricsPhysicsMath.SPRING_PLACEMENT_BASE_STIFFNESS
                        } else {
                            LyricsPhysicsMath.adaptiveSpringStiffness(
                                LyricsPhysicsMath.lineIntervalBefore(track.lines, scrollAnchorIndex),
                            )
                        }
                    }

                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(
                            start = 0.dp,
                            end = 0.dp,
                            top = lyricTopOffset + keepAliveZone,
                            bottom = keepAliveZone,
                        ),
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                compositingStrategy = CompositingStrategy.Offscreen
                                blendMode = BlendMode.Plus
                                alpha = lyricAlpha.value
                            }
                            .drawWithCache {
                                val topFadePx = topFadeHeight.toPx().coerceIn(0f, size.height * 0.45f)
                                val baseBottomFadePx = bottomFadeHeight.toPx()
                                val controlsVisibleFadePx =
                                    LyricsPhysicsMath.BOTTOM_EDGE_FADE_CONTROLS_VISIBLE_DP.dp.toPx()
                                val fullscreenFadePx = maxOf(
                                    baseBottomFadePx,
                                    LyricsPhysicsMath.BOTTOM_EDGE_FADE_FULLSCREEN_DP.dp.toPx(),
                                )
                                val topFadeBrush = if (topFadePx > 0.5f) {
                                    Brush.verticalGradient(
                                        0.00f to Color.Transparent,
                                        0.30f to Color.Black.copy(alpha = 0.22f),
                                        0.65f to Color.Black.copy(alpha = 0.72f),
                                        1.00f to Color.Black,
                                        startY = 0f,
                                        endY = topFadePx,
                                    )
                                } else {
                                    null
                                }
                                var cachedBottomFadePx = -1f
                                var cachedBottomFadeStartY = 0f
                                var cachedBottomFadeBrush: Brush? = null
                                var cachedControlsStops = Offset.Unspecified
                                var cachedControlsBrush: Brush? = null
                                onDrawWithContent {
                                    if (size.width <= 0f || size.height <= 0f) return@onDrawWithContent
                                    clipRect {
                                        this@onDrawWithContent.drawContent()
                                        // Draw ONLY the narrow top and bottom dissolve strips with
                                        // BlendMode.DstIn instead of overdrawing the entire middle
                                        // 70–80% of the viewport every frame.
                                        if (topFadeBrush != null) {
                                            drawRect(
                                                brush = topFadeBrush,
                                                topLeft = Offset.Zero,
                                                size = Size(size.width, topFadePx),
                                                blendMode = BlendMode.DstIn,
                                            )
                                        }
                                        val rawRange = latestControlsFadeRange(size.height)
                                        val controlsVisibility = if (rawRange != null && rawRange.start.isFinite()) {
                                            ((size.height - rawRange.start) /
                                                (size.height * 0.25f).coerceAtLeast(1f))
                                                .coerceIn(0f, 1f)
                                        } else {
                                            0f
                                        }
                                        val effectiveBottomFadePx = (if (rawRange != null) {
                                            fullscreenFadePx +
                                                (controlsVisibleFadePx - fullscreenFadePx) * controlsVisibility
                                        } else {
                                            baseBottomFadePx
                                        }).coerceIn(0f, (size.height - topFadePx).coerceAtLeast(0f))

                                        if (effectiveBottomFadePx > 0.5f) {
                                            if (abs(cachedBottomFadePx - effectiveBottomFadePx) > 0.25f) {
                                                cachedBottomFadePx = effectiveBottomFadePx
                                                val startY = (size.height - effectiveBottomFadePx).coerceAtLeast(topFadePx)
                                                cachedBottomFadeStartY = startY
                                                cachedBottomFadeBrush = Brush.verticalGradient(
                                                    0.00f to Color.Black,
                                                    0.25f to Color.Black.copy(alpha = 0.80f),
                                                    0.55f to Color.Black.copy(alpha = 0.36f),
                                                    0.82f to Color.Black.copy(alpha = 0.08f),
                                                    1.00f to Color.Transparent,
                                                    startY = startY,
                                                    endY = size.height,
                                                )
                                            }
                                            cachedBottomFadeBrush?.let { brush ->
                                                drawRect(
                                                    brush = brush,
                                                    topLeft = Offset(0f, cachedBottomFadeStartY),
                                                    size = Size(size.width, (size.height - cachedBottomFadeStartY).coerceAtLeast(0f)),
                                                    blendMode = BlendMode.DstIn,
                                                )
                                            }
                                        }
                                        if (rawRange != null &&
                                            rawRange.start < size.height &&
                                            rawRange.endInclusive > rawRange.start
                                        ) {
                                            val controlsRange = LyricsPhysicsMath.resolveBottomControlsFadeRange(
                                                rawRange = rawRange,
                                                viewportHeightPx = size.height,
                                                toolbarClearancePx = 0f,
                                                extraFadeLeadPx = 0f,
                                            )
                                            val desiredEnd = controlsRange.endInclusive.coerceIn(0f, size.height)
                                            val desiredStart = minOf(
                                                controlsRange.start,
                                                (desiredEnd - controlsVisibleFadePx).coerceAtLeast(0f),
                                            ).coerceIn(0f, desiredEnd)
                                            if (desiredEnd > desiredStart) {
                                                val stops = Offset(desiredStart, desiredEnd)
                                                if (cachedControlsStops != stops) {
                                                    cachedControlsStops = stops
                                                    cachedControlsBrush = Brush.verticalGradient(
                                                        0.00f to Color.Black,
                                                        0.25f to Color.Black.copy(alpha = 0.80f),
                                                        0.55f to Color.Black.copy(alpha = 0.36f),
                                                        0.82f to Color.Black.copy(alpha = 0.08f),
                                                        1.00f to Color.Transparent,
                                                        startY = desiredStart,
                                                        endY = desiredEnd,
                                                    )
                                                }
                                                cachedControlsBrush?.let { brush ->
                                                    drawRect(
                                                        brush = brush,
                                                        topLeft = Offset(0f, desiredStart),
                                                        size = Size(size.width, desiredEnd - desiredStart),
                                                        blendMode = BlendMode.DstIn,
                                                    )
                                                }
                                                val clearHeight = (size.height - desiredEnd).coerceAtLeast(0f)
                                                if (clearHeight > 0.5f) {
                                                    drawRect(
                                                        color = Color.Transparent,
                                                        topLeft = Offset(0f, desiredEnd),
                                                        size = Size(size.width, clearHeight),
                                                        blendMode = BlendMode.Clear,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            .layout { measurable, constraints ->
                                val extraHeightPx = (keepAliveZone * 2).roundToPx()
                                val placeable = measurable.measure(
                                    constraints.copy(
                                        maxHeight = constraints.maxHeight + extraHeightPx,
                                    ),
                                )
                                layout(constraints.maxWidth, constraints.maxHeight) {
                                    placeable.place(0, -keepAliveZone.roundToPx())
                                }
                            }
                            .testTag("lyrics_lazy_column"),
                    ) {
                        itemsIndexed(
                            items = track.lines,
                            key = { index, line -> "${trackKey}_${index}_${line.startTimeMs}_${line.isInterlude}" },
                        ) { index, line ->
                            val isFocused = index in focusState.allIndices
                            val distance = if (track.isSynced) {
                                LyricsPhysicsMath.distanceFromFocus(rowIndex = index, focus = focusState)
                            } else {
                                0
                            }
                            val signedDistance = if (track.isSynced) {
                                LyricsPhysicsMath.signedDistanceFromFocus(rowIndex = index, focus = focusState)
                            } else {
                                0
                            }
                            val waveSignedDistance = if (track.isSynced && scrollAnchorIndex >= 0) {
                                index - scrollAnchorIndex
                            } else {
                                signedDistance
                            }
                            val waveDelayMs = LyricsPhysicsMath.waveCascadeDelayMs(
                                signedDistance = waveSignedDistance,
                                isAutoAdvance = isForwardWaveCascade && !isSnapMode && !manualScroll.isBrowsing,
                            )

                            LyricsLineRow(
                                rowIndex = index,
                                isFocused = isFocused,
                                distanceFromFocus = distance,
                                signedDistanceFromFocus = signedDistance,
                                line = line,
                                isSynced = track.isSynced,
                                isPlaying = isPlaying && isLyricsVisiblyActive,
                                isBrowsing = manualScroll.isBrowsing,
                                isManualScrolling = manualScroll.isBrowsing && listState.isScrollInProgress,
                                animationsDisabled = animationsDisabled,
                                showTranslation = showTranslation,
                                showRomanization = showRomanization,
                                offsetMs = track.offsetMs,
                                positionProvider = smoothedPositionProvider,
                                redrawSignal = 0L,
                                redrawSignalProvider = redrawSignalProvider,
                                blurPool = blurPool,
                                isExpandedLayout = isExpandedLayout,
                                onLineClick = { clicked ->
                                    manualScroll.onLineSelected()
                                    isForwardWaveCascade = false
                                    val now = SystemClock.uptimeMillis()
                                    optimisticSeek.beginPreview(clicked.startTimeMs, now)
                                    smoothClock.rebase(clicked.startTimeMs, now)
                                    val nextFocus = LyricsPhysicsMath.resolveFocusState(
                                        lines = track.lines,
                                        positionMs = clicked.startTimeMs,
                                        offsetMs = 0L,
                                    )
                                    focusState = nextFocus
                                    scrollAnchorIndex = nextFocus.firstIndex
                                    onSeekTo(clicked.startTimeMs)
                                    redrawSignalState.longValue += 1L
                                },
                                onLineLongClick = { lineIdx, _ -> onOpenShareSheet(lineIdx) },
                                modifier = Modifier.lyricsSpringPlacement(
                                    lookaheadScope = this@LookaheadScope,
                                    itemKey = "${trackKey}_${index}_${line.startTimeMs}_$placementGeneration",
                                    isSnapMode = isSnapMode,
                                    stiffness = adaptiveStiffness,
                                    waveDelayMs = waveDelayMs,
                                ),
                            )
                        }

                        item(key = "lyrics_bottom_spacer") {
                            Spacer(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height((viewportMaxHeight * 0.72f).coerceAtLeast(240.dp)),
                            )
                        }
                    }
                }

                val previewLine = track.lines.getOrNull(manualPreviewIndex)?.takeIf { !it.isInterlude }
                androidx.compose.animation.AnimatedVisibility(
                    visible = manualScroll.isBrowsing && track.isSynced && previewLine != null,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .offset {
                            val clampedY = (anchorYPx - 16.dp.toPx())
                                .toInt()
                                .coerceIn(0, (viewportHeightPx * 0.42f).toInt().coerceAtLeast(0))
                            IntOffset(0, clampedY)
                        }
                        .onGloballyPositioned { coords ->
                            jumpPillBounds = coords.boundsInParent()
                        },
                ) {
                    if (previewLine != null) {
                        ManualTimelineIndicator(
                            timestampMs = previewLine.startTimeMs,
                            onJumpClick = {
                                haptics.confirm()
                                manualScroll.onLineSelected()
                                isForwardWaveCascade = false
                                val now = SystemClock.uptimeMillis()
                                optimisticSeek.beginPreview(previewLine.startTimeMs, now)
                                smoothClock.rebase(previewLine.startTimeMs, now)
                                val nextFocus = LyricsPhysicsMath.resolveFocusState(
                                    lines = track.lines,
                                    positionMs = previewLine.startTimeMs,
                                    offsetMs = 0L,
                                )
                                focusState = nextFocus
                                scrollAnchorIndex = nextFocus.firstIndex
                                onSeekTo(previewLine.startTimeMs)
                                redrawSignalState.longValue += 1L
                            },
                        )
                    }
                }
            }
        }

            if (showInternalBottomControls) {
                LyricsBottomControls(
                    hasTranslation = track.hasTranslation,
                    hasRomanization = track.hasRomanization,
                    isSynced = track.isSynced,
                    showTranslation = showTranslation,
                    showRomanization = showRomanization,
                    userOffsetMs = userOffsetMs,
                    onToggleTranslation = onToggleTranslation,
                    onToggleRomanization = onToggleRomanization,
                    onAdjustOffsetMs = onAdjustOffsetMs,
                    onResetOffsetMs = onResetOffsetMs,
                    onOpenShareSheet = {
                        onOpenShareSheet(focusState.firstIndex.takeIf { it >= 0 })
                    },
                )
            }
        }

        if (showFloatingActionButtons && floatingButtonsVisibility.hasAnyButton) {
            LyricsFloatingActionBar(
                showTranslation = showTranslation,
                showRomanization = showRomanization,
                visibility = floatingButtonsVisibility,
                alphaProvider = floatingControlsAlphaProvider,
                onToggleTranslation = onToggleTranslation,
                onToggleRomanization = onToggleRomanization,
                onTranslationButtonPositioned = { coords ->
                    translationButtonCoords = coords
                },
                onRomanizationButtonPositioned = { coords ->
                    romanizationButtonCoords = coords
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(
                        start = floatingActionHorizontalPadding,
                        end = floatingActionHorizontalPadding,
                        bottom = floatingActionBottomPadding,
                    ),
            )
        }
    }
}

private fun resolveBoundsInAnchor(
    anchor: LayoutCoordinates?,
    target: LayoutCoordinates?,
): Rect? {
    if (anchor == null || target == null || !anchor.isAttached || !target.isAttached) return null
    return runCatching {
        anchor.localBoundingBoxOf(target, clipBounds = false)
    }.getOrNull()
}

internal fun createViewportEdgeFadeBrush(
    heightPx: Float,
    topFadePx: Float,
    bottomFadePx: Float,
): Brush? {
    if (heightPx <= 0f || (topFadePx <= 0f && bottomFadePx <= 0f)) return null
    val topFraction = (topFadePx / heightPx).coerceIn(0f, 0.45f)
    val bottomFraction = (bottomFadePx / heightPx).coerceIn(0f, (1f - topFraction).coerceAtLeast(0f))
    val bottomStart = (1f - bottomFraction).coerceAtLeast(topFraction)

    val stops = ArrayList<Pair<Float, Color>>(10)
    if (topFraction > 0f) {
        stops.add(0f to Color.Transparent)
        stops.add((topFraction * 0.30f) to Color.Black.copy(alpha = 0.22f))
        stops.add((topFraction * 0.65f) to Color.Black.copy(alpha = 0.72f))
        stops.add(topFraction to Color.Black)
    } else {
        stops.add(0f to Color.Black)
    }

    if (bottomFraction > 0f) {
        stops.add(bottomStart to Color.Black)
        stops.add((bottomStart + bottomFraction * 0.25f).coerceIn(bottomStart, 1f) to Color.Black.copy(alpha = 0.80f))
        stops.add((bottomStart + bottomFraction * 0.55f).coerceIn(bottomStart, 1f) to Color.Black.copy(alpha = 0.36f))
        stops.add((bottomStart + bottomFraction * 0.82f).coerceIn(bottomStart, 1f) to Color.Black.copy(alpha = 0.08f))
        stops.add(1f to Color.Transparent)
    } else {
        stops.add(1f to Color.Black)
    }

    return Brush.verticalGradient(
        colorStops = stops.toTypedArray(),
        endY = heightPx,
    )
}

internal fun shouldRunLyricsAutoScroll(
    isVisiblyActive: Boolean,
    isSynced: Boolean,
    targetIndex: Int,
    isBrowsing: Boolean,
): Boolean = isVisiblyActive && isSynced && targetIndex >= 0 && !isBrowsing

private suspend fun runInterruptibleLyricJump(
    restoreVisibility: suspend () -> Unit,
    jump: suspend () -> Boolean,
): Boolean = coroutineScope {
    var completed = false
    launch {
        try {
            completed = jump()
        } finally {
            if (!completed) {
                withContext(NonCancellable) { restoreVisibility() }
            }
        }
    }.join()
    completed
}

private const val SNAP_FADE_OUT_MS: Int = 120
private const val SNAP_FADE_IN_MS: Int = 180
