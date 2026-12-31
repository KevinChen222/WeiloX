package com.amplayer.navidrome.core.lyrics.ui

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.preferredFrameRate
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
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.amplayer.navidrome.core.designsystem.automation.AutomationTargetHookSpec
import com.amplayer.navidrome.core.designsystem.automation.RegisterAutomationScrollHook
import com.amplayer.navidrome.core.designsystem.automation.automationTargetHook
import com.amplayer.navidrome.core.designsystem.theme.LocalAmCustomFontFamily
import com.amplayer.navidrome.core.lyrics.physics.LyricsOptimisticSeekGuard
import com.amplayer.navidrome.core.lyrics.physics.LyricsPhysicsMath
import com.amplayer.navidrome.core.lyrics.physics.LyricsSmoothPlaybackClock
import com.amplayer.navidrome.core.lyrics.physics.LyricsSweepMath
import com.amplayer.navidrome.core.lyrics.physics.rememberLyricsDepthBlurPool
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.VoiceAgent
import com.amplayer.navidrome.core.model.LyricsTrack
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Live Lyrics viewport.
 *
 * - Pure-Kotlin GPU `translationY` staggered wave spring (`stiffness = 165f..235f`,
 *   `dampingRatio = 0.90f`, `+50ms` top-to-bottom delay capped at 8 rows = `400ms`) driven by a
 *   single `withFrameNanos` choreographer loop without `LookaheadScope` relayouts.
 * - Density-scaled depth-of-field blur (capped at `18px` across `1.5px` quantized `TileMode.Clamp`
 *   slots) and calibrated `BlendMode.Plus` alpha ladder, clearing immediately on manual browsing.
 * - Pre-allocated `DstIn` edge fade gradients for top (`~68dp`) and bottom (`~72dp..~132dp`)
 *   dissolve without per-frame gradient allocations.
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
    inactiveLineBlurEnabled: Boolean = true,
    keepScreenOn: Boolean = false,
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
    emptyPlaceholderBottomPadding: Dp = 0.dp,
    preferredHighRefreshRateHz: Float = DEFAULT_LYRICS_HIGH_REFRESH_HZ,
    onHighRefreshMotionChanged: ((Boolean) -> Unit)? = null,
) {
    val density = LocalDensity.current
    val blurPool = rememberLyricsDepthBlurPool()
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    val isStarted = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val isLyricsVisiblyActive = isActive && isStarted
    val animationsDisabled by rememberAnimationsDisabledState()

    val latestKeepScreenOn by rememberUpdatedState(keepScreenOn)
    val latestIsLyricsActive by rememberUpdatedState(isActive)
    val hostView = LocalView.current
    val keepScreenOnLease = remember(hostView) {
        LyricsKeepScreenOnLease { keepOn -> hostView.keepScreenOn = keepOn }
    }
    DisposableEffect(lifecycleOwner, keepScreenOnLease) {
        val observer = LifecycleEventObserver { _, event ->
            val lifecycleStarted = if (event == Lifecycle.Event.ON_ANY) {
                lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            } else {
                event.targetState.isAtLeast(Lifecycle.State.STARTED)
            }
            keepScreenOnLease.update(
                LyricsKeepScreenOnPolicy.shouldKeepScreenOn(
                    keepScreenOnEnabled = latestKeepScreenOn,
                    isLyricsActive = latestIsLyricsActive,
                    isLifecycleStarted = lifecycleStarted,
                ),
            )
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        keepScreenOnLease.update(
            LyricsKeepScreenOnPolicy.shouldKeepScreenOn(
                keepScreenOnEnabled = latestKeepScreenOn,
                isLyricsActive = latestIsLyricsActive,
                isLifecycleStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
            ),
        )
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            keepScreenOnLease.release()
        }
    }
    SideEffect {
        keepScreenOnLease.update(
            LyricsKeepScreenOnPolicy.shouldKeepScreenOn(
                keepScreenOnEnabled = keepScreenOn,
                isLyricsActive = isActive,
                isLifecycleStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
            ),
        )
    }

    val latestPositionProvider by rememberUpdatedState(positionProvider)
    val latestControlsFadeRange by rememberUpdatedState(controlsFadeRange)
    val latestOnLowerHalfTap by rememberUpdatedState(onLowerHalfTap)
    val latestOnUserVerticalPreScroll by rememberUpdatedState(onUserVerticalPreScroll)
    val latestOnActiveLineIndexChanged by rememberUpdatedState(onActiveLineIndexChanged)
    val latestIsActive by rememberUpdatedState(isLyricsVisiblyActive)
    val latestShowFloatingActionButtons by rememberUpdatedState(showFloatingActionButtons)
    val latestFloatingControlsAlphaProvider by rememberUpdatedState(floatingControlsAlphaProvider)
    val latestOnSeekTo by rememberUpdatedState(onSeekTo)
    val latestOnOpenShareSheet by rememberUpdatedState(onOpenShareSheet)
    val latestOnHighRefreshMotionChanged by rememberUpdatedState(onHighRefreshMotionChanged)
    var reportedHighRefreshMotion by remember { mutableStateOf(false) }

    LaunchedEffect(reportedHighRefreshMotion) {
        latestOnHighRefreshMotionChanged?.invoke(reportedHighRefreshMotion)
    }
    LaunchedEffect(track == null || track.isEmpty, isLyricsVisiblyActive, animationsDisabled) {
        if (track == null || track.isEmpty || !isLyricsVisiblyActive || animationsDisabled) {
            reportedHighRefreshMotion = false
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            latestOnHighRefreshMotionChanged?.invoke(false)
        }
    }
    val floatingButtonsVisibility = remember(track) {
        LyricsFloatingActionMath.resolveButtonsVisibility(track)
    }
    val sessionLayoutResources = LocalLyricsSessionLayoutResources.current
    val sharedTextMeasurer = sessionLayoutResources?.textMeasurer ?: rememberTextMeasurer(cacheSize = 256)
    val sharedSweepShaderCache = remember { KaraokeSweepShaderCache() }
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

    // Release cached hardware blur RenderEffects after a 500ms grace delay on close, or
    // immediately when inactive-line blur is turned off.
    LaunchedEffect(isLyricsVisiblyActive, inactiveLineBlurEnabled, blurPool) {
        if (!isLyricsVisiblyActive) {
            delay(LyricsPhysicsMath.LYRICS_BLUR_POOL_CLEANUP_DELAY_MS)
            blurPool.clear()
        } else if (!inactiveLineBlurEnabled) {
            blurPool.clear()
        }
    }

    DisposableEffect(blurPool, sharedSweepShaderCache) {
        onDispose {
            blurPool.clear()
            sharedSweepShaderCache.clear()
        }
    }

    Box(
        modifier = modifier.fillMaxSize().testTag("apple_music_lyrics_view")
            .automationTargetHook(AutomationTargetHookSpec("player.lyrics.canvas", role = "custom", onClick = onLowerHalfTap)),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
        if (isLoading && (track == null || track.isEmpty)) {
            LyricsEmptyPlaceholder(
                title = androidx.compose.ui.res.stringResource(R.string.lyrics_loading),
                subtitle = null,
                actionLabel = null,
                onAction = null,
                modifier = Modifier
                    .weight(1f)
                    .padding(bottom = emptyPlaceholderBottomPadding),
            )
            return@Column
        }

        if (track == null || track.isEmpty) {
            LyricsEmptyPlaceholder(
                title = androidx.compose.ui.res.stringResource(R.string.lyrics_empty_title),
                subtitle = androidx.compose.ui.res.stringResource(R.string.lyrics_empty_subtitle),
                actionLabel = if (onRetryFetch != null) androidx.compose.ui.res.stringResource(R.string.lyrics_retry_fetch) else null,
                onAction = onRetryFetch,
                modifier = Modifier
                    .weight(1f)
                    .padding(bottom = emptyPlaceholderBottomPadding),
            )
            return@Column
        }

        val trackKey = "${track.serverId.value}_${track.songId}"
        val sharedSessionCache = resolveReusableSessionLayoutCache(sessionLayoutResources, track.serverId.value, track.songId)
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
        val listState = remember(trackKey) { LazyListState(firstVisibleItemIndex = initialFocus.firstIndex.coerceAtLeast(0)) }
        RegisterAutomationScrollHook("player.lyrics.canvas", listState = listState)
        val manualScroll = remember(trackKey) { LyricManualScrollState() }
        val waveChain = remember(trackKey) { LyricsWaveSpringChain() }
        val ownedLayoutCache = remember(trackKey, sharedSessionCache) { if (sharedSessionCache == null) LyricsLineLayoutCache(maxEntries = 192) else null }
        val layoutCache = sharedSessionCache ?: ownedLayoutCache!!
        val lyricAlpha = remember(trackKey) { Animatable(1f) }

        var focusState by remember(trackKey) { mutableStateOf(initialFocus) }
        var scrollAnchorIndex by remember(trackKey) { mutableIntStateOf(initialFocus.firstIndex) }
        val redrawSignalState = remember(trackKey) { mutableLongStateOf(0L) }
        val redrawSignalProvider = remember(redrawSignalState) { { redrawSignalState.longValue } }
        val lastAutoScrolledAnchorRef = remember(trackKey) { intArrayOf(initialFocus.firstIndex) }
        val suppressWaveOnNextScrollRef = remember(trackKey) { booleanArrayOf(false) }

        DisposableEffect(ownedLayoutCache) { onDispose { ownedLayoutCache?.clear() } }

        LaunchedEffect(trackKey, userOffsetMs) {
            smoothClock.reset()
            optimisticSeek.cancel()
        }

        LaunchedEffect(trackKey, focusState.firstIndex) {
            latestOnActiveLineIndexChanged?.invoke(focusState.firstIndex)
        }

        // Keep a bounded high-refresh window around synced focus/scroll-anchor changes so
        // scale/blur/alpha settle at 120Hz alongside the wave spring, then immediately drop back
        // to idle/default refresh rate once motion settles.
        var isFocusTransitionWindowActive by remember(trackKey) { mutableStateOf(false) }
        val hasTrackedInitialFocusRef = remember(trackKey) { booleanArrayOf(false) }
        LaunchedEffect(
            trackKey,
            focusState.firstIndex,
            scrollAnchorIndex,
            isLyricsVisiblyActive,
            animationsDisabled,
        ) {
            if (!track.isSynced || !isLyricsVisiblyActive || animationsDisabled) {
                isFocusTransitionWindowActive = false
                return@LaunchedEffect
            }
            if (!hasTrackedInitialFocusRef[0]) {
                hasTrackedInitialFocusRef[0] = true
                return@LaunchedEffect
            }
            isFocusTransitionWindowActive = true
            try {
                delay(FOCUS_HIGH_REFRESH_WINDOW_MS)
            } finally {
                isFocusTransitionWindowActive = false
            }
        }

        val isHighRefreshMotionActive by remember(
            waveChain,
            listState,
            isLyricsVisiblyActive,
            animationsDisabled,
        ) {
            derivedStateOf {
                LyricsSweepMath.shouldRequestHighRefreshRate(
                    isVisiblyActive = isLyricsVisiblyActive,
                    animationsDisabled = animationsDisabled,
                    isWaveActive = waveChain.isActive,
                    isFocusTransitionActive = isFocusTransitionWindowActive,
                    isScrollInProgress = listState.isScrollInProgress,
                )
            }
        }
        LaunchedEffect(isHighRefreshMotionActive) {
            reportedHighRefreshMotion = isHighRefreshMotionActive
        }

        // Drive all staggered row wave offsets on a single Choreographer frame loop; idles at 0%
        // CPU/GPU as soon as all tracked rows settle.
        LaunchedEffect(waveChain, animationsDisabled, isStarted, isLyricsVisiblyActive) {
            if (animationsDisabled || !isStarted || !isLyricsVisiblyActive) {
                waveChain.reset()
                return@LaunchedEffect
            }
            snapshotFlow { waveChain.isActive }.collect { active ->
                if (!active) return@collect
                var prevNanos = 0L
                while (waveChain.isActive) {
                    withFrameNanos { frameNanos ->
                        val dt = if (prevNanos == 0L) {
                            1f / 120f
                        } else {
                            (frameNanos - prevNanos) / 1_000_000_000f
                        }
                        prevNanos = frameNanos
                        waveChain.advance(dt)
                    }
                }
            }
        }

        // Track drag interactions and coordinate the 5000ms grace timer + fling settle.
        LaunchedEffect(listState, manualScroll, waveChain, isActive, isStarted) {
            if (!isActive || !isStarted) {
                manualScroll.onHidden()
                waveChain.reset()
                return@LaunchedEffect
            }
            try {
                coroutineScope {
                    launch {
                        listState.interactionSource.interactions.collect { interaction ->
                            when (interaction) {
                                is DragInteraction.Start -> {
                                    optimisticSeek.cancel()
                                    waveChain.reset()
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

        val nestedScrollConnection = remember(manualScroll, waveChain) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (source == NestedScrollSource.UserInput) {
                        val deltaY = available.y
                        if (deltaY != 0f && latestIsActive) {
                            waveChain.reset()
                            manualScroll.onUserScroll()
                        }
                        latestOnUserVerticalPreScroll?.invoke(deltaY)
                    }
                    return Offset.Zero
                }
            }
        }

        val targetBrowsingInactiveAlpha = when {
            !track.isSynced -> LyricsPhysicsMath.ACTIVE_LINE_LUMINANCE
            manualScroll.isBrowsing -> LyricsPhysicsMath.BROWSING_INACTIVE_LINE_LUMINANCE
            else -> LyricsPhysicsMath.KARAOKE_INACTIVE_ALPHA
        }
        val browsingInactiveAlphaState = animateFloatAsState(
            targetValue = targetBrowsingInactiveAlpha,
            animationSpec = if (animationsDisabled) {
                snap()
            } else {
                tween(
                    durationMillis = LyricsPhysicsMath.BLUR_EXIT_DURATION_MS,
                    easing = EaseInOut,
                )
            },
            label = "lyricsBrowsingInactiveAlpha",
        )
        val browsingInactiveAlphaProvider = remember(browsingInactiveAlphaState) {
            { browsingInactiveAlphaState.value }
        }

        val stableOnLineClick = remember(
            trackKey,
            track.lines,
            manualScroll,
            optimisticSeek,
            smoothClock,
            redrawSignalState,
        ) {
            { clicked: LyricLine ->
                manualScroll.onLineSelected()
                suppressWaveOnNextScrollRef[0] = true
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
                latestOnSeekTo(clicked.startTimeMs)
                redrawSignalState.longValue += 1L
            }
        }
        val stableOnLineLongClick = remember(trackKey) {
            { lineIdx: Int, _: LyricLine ->
                latestOnOpenShareSheet(lineIdx)
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .nestedScroll(nestedScrollConnection),
        ) {
            val viewportMaxHeight = maxHeight
            val viewportWidthPx = if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                with(density) { maxWidth.roundToPx() }
            }
            val keepAliveZone = if (animationsDisabled) 0.dp else viewportMaxHeight.coerceAtMost(112.dp)
            val keepAliveZonePx = with(density) { keepAliveZone.roundToPx() }
            val lyricTopOffsetPx = with(density) { lyricTopOffset.roundToPx() }

            // Pre-warm TextMeasurer + PreparedKaraokeLine layout cache in small idle batches (2 lines
            // per frame) while not scrolling so approaching rows incur zero shaping cost.
            val currentLyricsFontFamily = LocalAmCustomFontFamily.current ?: FontFamily.Default
            val deferBackgroundPrewarm = LocalLyricsDeferBackgroundPrewarm.current
            LaunchedEffect(
                trackKey, track.lines,
                viewportWidthPx,
                isExpandedLayout,
                currentLyricsFontFamily,
                isLyricsVisiblyActive, deferBackgroundPrewarm,
                sharedTextMeasurer, layoutCache,
            ) {
                if (!shouldRunLyricsBackgroundPrewarm(viewportWidthPx, track.lines.size, isLyricsVisiblyActive, deferBackgroundPrewarm)) return@LaunchedEffect
                val mainFontSize = if (isExpandedLayout) 34.sp else 29.sp
                val bgFontSize = (mainFontSize.value * LyricsPhysicsMath.BG_VOCAL_FONT_SCALE).sp
                val mainStyleStart = createMainLyricsTextStyle(currentLyricsFontFamily, mainFontSize, TextAlign.Start)
                val mainStyleEnd = createMainLyricsTextStyle(currentLyricsFontFamily, mainFontSize, TextAlign.End)
                val bgStyleStart = createBgLyricsTextStyle(currentLyricsFontFamily, bgFontSize, TextAlign.Start)
                val bgStyleEnd = createBgLyricsTextStyle(currentLyricsFontFamily, bgFontSize, TextAlign.End)
                val sidePadPx = with(density) {
                    LyricsPhysicsMath.LYRICS_ROW_HORIZONTAL_PADDING_DP.dp.roundToPx()
                }
                val innerWidthPx = (viewportWidthPx - sidePadPx * 2).coerceAtLeast(1)
                val maxLiftDp = LyricsPhysicsMath.SYLLABLE_LIFT_DP +
                    abs(LyricsPhysicsMath.LONG_SYLLABLE_MAX_FLOAT_DP)
                val topHeadroomPx = with(density) { (maxLiftDp + 2f).dp.toPx() }
                val maxLiftPx = with(density) { maxLiftDp.dp.toPx() }
                val glowOutsetPx = with(density) {
                    (LyricsPhysicsMath.LONG_SYLLABLE_GLOW_BLUR_DP * 1.6f).dp.toPx()
                }
                val autospaceGapPx = with(density) {
                    if (mainFontSize.isSpecified) (mainFontSize * CJK_LATIN_AUTOSPACE_EM).toPx() else 0f
                }
                val bgMaxLiftDp = maxLiftDp * LyricsPhysicsMath.BG_VOCAL_LIFT_SCALE
                val bgHeadroomPx = with(density) { (bgMaxLiftDp + 2f).dp.toPx() }
                val bgMaxLiftPx = with(density) { bgMaxLiftDp.dp.toPx() }
                val bgAutospaceGapPx = with(density) {
                    if (bgFontSize.isSpecified) (bgFontSize * CJK_LATIN_AUTOSPACE_EM).toPx() else 0f
                }

                // Wait for initial render pass to settle before warming remaining lines.
                withFrameNanos { }

                val total = track.lines.size
                val anchor = scrollAnchorIndex.coerceIn(0, total - 1)
                val visited = BooleanArray(total)
                val orderedIndices = IntArray(total)
                var writePos = 0
                orderedIndices[writePos++] = anchor
                visited[anchor] = true
                var offset = 1
                while (writePos < total) {
                    val fwd = anchor + offset
                    if (fwd < total && !visited[fwd]) {
                        visited[fwd] = true
                        orderedIndices[writePos++] = fwd
                    }
                    val bwd = anchor - offset
                    if (bwd >= 0 && !visited[bwd]) {
                        visited[bwd] = true
                        orderedIndices[writePos++] = bwd
                    }
                    offset += 1
                }

                var warmedInBatch = 0
                for (i in 0 until total) {
                    if (listState.isScrollInProgress || waveChain.isActive) {
                        snapshotFlow { !listState.isScrollInProgress && !waveChain.isActive }
                            .first { it }
                    }
                    val line = track.lines[orderedIndices[i]]
                    if (line.isInterlude || line.text.isEmpty()) continue
                    val isSecondary = line.voiceAgent == VoiceAgent.SECONDARY
                    val isRtl = containsRtlCharacters(line.text) ||
                        line.words.any { containsRtlCharacters(it.text) }
                    val isRightAligned = if (isSecondary) !isRtl else isRtl
                    val mainStyle = if (isRightAligned) mainStyleEnd else mainStyleStart
                    val bgStyle = if (isRightAligned) bgStyleEnd else bgStyleStart
                    val widthPx = (innerWidthPx * if (isSecondary) 0.86f else 0.92f)
                        .roundToInt()
                        .coerceAtLeast(1)

                    if (line.isWordSynced) {
                        layoutCache.getOrMeasureKaraoke(
                            line = line,
                            textMeasurer = sharedTextMeasurer,
                            textStyle = mainStyle,
                            maxWidthPx = widthPx,
                            isRightAligned = isRightAligned,
                            topHeadroomPx = topHeadroomPx,
                            maxLiftPx = maxLiftPx,
                            glowOutsetPx = glowOutsetPx,
                            autospaceGapPx = autospaceGapPx,
                        )
                    } else {
                        val styled = layoutCache.getOrBuildAutospacedText(line.text, mainFontSize)
                        layoutCache.getOrMeasurePlain(
                            text = line.text,
                            autospacedText = styled,
                            textMeasurer = sharedTextMeasurer,
                            textStyle = mainStyle,
                            maxWidthPx = widthPx,
                        )
                    }
                    for (bgLine in line.backgroundLines) {
                        if (bgLine.text.isEmpty()) continue
                        if (bgLine.isWordSynced) {
                            layoutCache.getOrMeasureKaraoke(
                                line = bgLine,
                                textMeasurer = sharedTextMeasurer,
                                textStyle = bgStyle,
                                maxWidthPx = widthPx,
                                isRightAligned = isRightAligned,
                                topHeadroomPx = bgHeadroomPx,
                                maxLiftPx = bgMaxLiftPx,
                                glowOutsetPx = glowOutsetPx,
                                autospaceGapPx = bgAutospaceGapPx,
                            )
                        } else {
                            val styledBg = layoutCache.getOrBuildAutospacedText(bgLine.text, bgFontSize)
                            layoutCache.getOrMeasurePlain(
                                text = bgLine.text,
                                autospacedText = styledBg,
                                textMeasurer = sharedTextMeasurer,
                                textStyle = bgStyle,
                                maxWidthPx = widthPx,
                            )
                        }
                    }

                    warmedInBatch += 1
                    if (warmedInBatch >= 2) {
                        warmedInBatch = 0
                        withFrameNanos { }
                    }
                }
            }

            // Auto-scroll to the active scroll anchor (which may lead vocal start slightly during
            // active playback) via atomic scrollBy + GPU wave spring counter-offset, or quick
            // cross-fade snap for long jumps.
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

                val prevAnchorIndex = lastAutoScrolledAnchorRef[0]
                val waveSuppressed = suppressWaveOnNextScrollRef[0]
                suppressWaveOnNextScrollRef[0] = false
                lastAutoScrolledAnchorRef[0] = targetIndex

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
                        waveChain.reset()
                    } else {
                        val currentLayout = listState.layoutInfo
                        val targetItem = currentLayout.visibleItemsInfo.firstOrNull { it.index == targetIndex }
                        if (targetItem != null) {
                            val anchor = currentLayout.viewportStartOffset + lyricTopOffsetPx + keepAliveZonePx
                            val delta = (targetItem.offset - anchor).toFloat()
                            if (abs(delta) > 0.5f) {
                                val consumedDelta = listState.scrollBy(delta)
                                val currentFocus = focusState
                                val focusStart = currentFocus.allIndices.firstOrNull() ?: targetIndex
                                val focusEnd = currentFocus.allIndices.lastOrNull() ?: targetIndex
                                val isAutoAdvance = track.isSynced &&
                                    latestIsActive &&
                                    !waveSuppressed &&
                                    !manualScroll.isBrowsing &&
                                    !animationsDisabled &&
                                    prevAnchorIndex >= 0 &&
                                    targetIndex > prevAnchorIndex &&
                                    (targetIndex - prevAnchorIndex) <= 2
                                val adaptiveStiffness = LyricsPhysicsMath.adaptiveSpringStiffness(
                                    LyricsPhysicsMath.lineIntervalBefore(track.lines, targetIndex),
                                )
                                waveChain.onScrollShift(
                                    deltaPx = consumedDelta,
                                    focusStartIndex = focusStart,
                                    focusEndIndex = focusEnd,
                                    isAutoAdvance = isAutoAdvance,
                                    stiffness = adaptiveStiffness,
                                    animationsDisabled = animationsDisabled,
                                )
                            }
                        } else {
                            listState.scrollToItem(index = targetIndex, scrollOffset = 0)
                            waveChain.reset()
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

            val lowerHalfTapModifier = if (onLowerHalfTap != null) {
                Modifier.pointerInput(Unit) {
                    val floatingButtonSlopPx = LyricsFloatingActionMath.TAP_EXCLUSION_SLOP_DP.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(
                            requireUnconsumed = false,
                            pass = PointerEventPass.Initial,
                        )
                        val isLowerHalf = down.position.y >= size.height / 2f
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
                                if (isLowerHalf && !moved && !inFloatingButtons) {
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

            val hasEdgeFadeConfigured = topFadeHeight > 0.5.dp || bottomFadeHeight > 0.5.dp
            Box(
                modifier = Modifier.fillMaxSize().clipToBounds().onGloballyPositioned { viewportBoxCoords = it }.then(lowerHalfTapModifier),
            ) {
                val isBrowsingNow = manualScroll.isBrowsing
                val isManualScrollingNow = isBrowsingNow && listState.isScrollInProgress
                val requestedFrameRateHz = if (isHighRefreshMotionActive) {
                    preferredHighRefreshRateHz.takeIf { it.isFinite() && it >= 60f }
                        ?: DEFAULT_LYRICS_HIGH_REFRESH_HZ
                } else {
                    0f
                }
                val lineKeys = remember(trackKey, track.lines) {
                    Array(track.lines.size) { index ->
                        val line = track.lines[index]
                        "${trackKey}_${index}_${line.startTimeMs}_${line.isInterlude}"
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
                        .preferredFrameRate(requestedFrameRateHz)
                        .graphicsLayer {
                            val currentAlpha = lyricAlpha.value
                            compositingStrategy = if (hasEdgeFadeConfigured || currentAlpha < 0.999f) {
                                CompositingStrategy.Offscreen
                            } else {
                                CompositingStrategy.Auto
                            }
                            blendMode = BlendMode.Plus
                            alpha = currentAlpha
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
                            onDrawWithContent {
                                if (size.width <= 0f || size.height <= 0f) return@onDrawWithContent
                                clipRect {
                                    this@onDrawWithContent.drawContent()
                                    if (topFadePx > 0.5f) {
                                        withTransform({
                                            scale(
                                                scaleX = 1f,
                                                scaleY = topFadePx / UNIT_MASK_SPAN_PX,
                                                pivot = Offset.Zero,
                                            )
                                        }) {
                                            drawRect(
                                                brush = UNIT_TOP_EDGE_FADE_BRUSH,
                                                topLeft = Offset.Zero,
                                                size = Size(size.width, UNIT_MASK_SPAN_PX),
                                                blendMode = BlendMode.DstIn,
                                            )
                                        }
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
                                        val startY = (size.height - effectiveBottomFadePx).coerceAtLeast(topFadePx)
                                        val bandHeight = (size.height - startY).coerceAtLeast(0f)
                                        if (bandHeight > 0.5f) {
                                            withTransform({
                                                translate(left = 0f, top = startY)
                                                scale(
                                                    scaleX = 1f,
                                                    scaleY = bandHeight / UNIT_MASK_SPAN_PX,
                                                    pivot = Offset.Zero,
                                                )
                                            }) {
                                                drawRect(
                                                    brush = UNIT_BOTTOM_EDGE_FADE_BRUSH,
                                                    topLeft = Offset.Zero,
                                                    size = Size(size.width, UNIT_MASK_SPAN_PX),
                                                    blendMode = BlendMode.DstIn,
                                                )
                                            }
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
                                        val bandHeight = desiredEnd - desiredStart
                                        if (bandHeight > 0.5f) {
                                            withTransform({
                                                translate(left = 0f, top = desiredStart)
                                                scale(
                                                    scaleX = 1f,
                                                    scaleY = bandHeight / UNIT_MASK_SPAN_PX,
                                                    pivot = Offset.Zero,
                                                )
                                            }) {
                                                drawRect(
                                                    brush = UNIT_BOTTOM_EDGE_FADE_BRUSH,
                                                    topLeft = Offset.Zero,
                                                    size = Size(size.width, UNIT_MASK_SPAN_PX),
                                                    blendMode = BlendMode.DstIn,
                                                )
                                            }
                                        }
                                        if (desiredEnd > desiredStart) {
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
                        key = { index, _ -> lineKeys[index] },
                        contentType = { _, line -> if (line.isInterlude) "interlude" else "lyric_line" },
                    ) { index, line ->
                        val isFocused = index in focusState.allIndices
                        val signedDistance = if (track.isSynced) {
                            LyricsPhysicsMath.signedDistanceFromFocus(rowIndex = index, focus = focusState)
                                .coerceIn(-2, 5)
                        } else {
                            0
                        }
                        val distance = abs(signedDistance)

                        LyricsLineRow(
                            rowIndex = index,
                            isFocused = isFocused,
                            distanceFromFocus = distance,
                            signedDistanceFromFocus = signedDistance,
                            line = line,
                            isSynced = track.isSynced,
                            isPlaying = isPlaying && isLyricsVisiblyActive,
                            isBrowsing = isBrowsingNow,
                            isManualScrolling = isManualScrollingNow,
                            animationsDisabled = animationsDisabled,
                            showTranslation = showTranslation,
                            showRomanization = showRomanization,
                            offsetMs = track.offsetMs,
                            positionProvider = smoothedPositionProvider,
                            redrawSignal = 0L,
                            redrawSignalProvider = redrawSignalProvider,
                            blurPool = blurPool,
                            inactiveLineBlurEnabled = inactiveLineBlurEnabled,
                            isStarted = isStarted,
                            isExpandedLayout = isExpandedLayout,
                            onLineClick = stableOnLineClick,
                            onLineLongClick = stableOnLineLongClick,
                            viewportWidthPx = viewportWidthPx,
                            browsingInactiveAlphaProvider = browsingInactiveAlphaProvider,
                            sharedTextMeasurer = sharedTextMeasurer,
                            layoutCache = layoutCache,
                            sharedSweepShaderCache = sharedSweepShaderCache,
                            modifier = Modifier.lyricsWaveOffset(
                                chain = waveChain,
                                rowIndex = index,
                            ),
                        )
                    }

                    item(key = "lyrics_bottom_spacer", contentType = "bottom_spacer") {
                        Spacer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height((viewportMaxHeight * 0.72f).coerceAtLeast(240.dp)),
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

/**
 * Pure gating policy for the lyrics-page keep-screen-awake preference.
 */
internal object LyricsKeepScreenOnPolicy {
    fun shouldKeepScreenOn(
        keepScreenOnEnabled: Boolean,
        isLyricsActive: Boolean,
        isLifecycleStarted: Boolean,
    ): Boolean = keepScreenOnEnabled && isLyricsActive && isLifecycleStarted
}

/**
 * Release-safe lease tracking whether this lyrics viewport currently holds a keep-screen-on
 * request against its host view, preventing both battery leaks on exit and clobbering unrelated
 * holders when keep-screen-on was never acquired.
 */
internal class LyricsKeepScreenOnLease(
    private val applyKeepScreenOn: (Boolean) -> Unit,
) {
    var isHolding: Boolean = false
        private set

    fun update(shouldKeepScreenOn: Boolean) {
        if (shouldKeepScreenOn == isHolding) return
        isHolding = shouldKeepScreenOn
        applyKeepScreenOn(shouldKeepScreenOn)
    }

    fun release() {
        if (!isHolding) return
        isHolding = false
        applyKeepScreenOn(false)
    }
}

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

private const val UNIT_MASK_SPAN_PX: Float = 1000f

private val UNIT_TOP_EDGE_FADE_BRUSH: Brush = Brush.verticalGradient(
    0.00f to Color.Transparent,
    0.30f to Color.Black.copy(alpha = 0.22f),
    0.65f to Color.Black.copy(alpha = 0.72f),
    1.00f to Color.Black,
    startY = 0f,
    endY = UNIT_MASK_SPAN_PX,
)

private val UNIT_BOTTOM_EDGE_FADE_BRUSH: Brush = Brush.verticalGradient(
    0.00f to Color.Black,
    0.25f to Color.Black.copy(alpha = 0.80f),
    0.55f to Color.Black.copy(alpha = 0.36f),
    0.82f to Color.Black.copy(alpha = 0.08f),
    1.00f to Color.Transparent,
    startY = 0f,
    endY = UNIT_MASK_SPAN_PX,
)

private const val SNAP_FADE_OUT_MS: Int = 120
private const val SNAP_FADE_IN_MS: Int = 180
private const val DEFAULT_LYRICS_HIGH_REFRESH_HZ: Float = 120f
private const val FOCUS_HIGH_REFRESH_WINDOW_MS: Long = 420L
