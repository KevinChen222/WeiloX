package com.amplayer.navidrome.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import ui.feice.mochi.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import android.content.Context
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import ui.feice.mochi.effect.content.MochiMorphIcon
import ui.feice.mochi.effect.content.mochiBounce
import ui.feice.mochi.effect.mask.mochiScrollFadeMask
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackUiState
import kotlin.math.abs
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val QUEUE_ITEM_KEY_PREFIX = "q_"

private val LocalQueueHorizontalMetrics = staticCompositionLocalOf { computeQueueHorizontalMetrics(0f) }

private sealed interface QueueDisplayEntry {
    val key: String
    val contentType: String

    data class Header(
        override val key: String,
        val title: String,
    ) : QueueDisplayEntry {
        override val contentType: String get() = "queue_header"
    }

    data class Track(
        val item: PlaybackQueueItem,
        val absoluteIndex: Int,
        val rowTestTag: String,
        val showDivider: Boolean,
        val hideDividerForDrag: Boolean = false,
    ) : QueueDisplayEntry {
        override val key: String get() = "$QUEUE_ITEM_KEY_PREFIX${item.queueItemId}"
        override val contentType: String get() = "queue_track"
    }
}

/**
 * Embedded Up Next & History queue panel:
 * - 3 equal-width icon-only translucent pill toggles (`Shuffle / Repeat / ∞ Autoplay`).
 * - Borderless `48dp` artwork track rows with iOS full-bleed press highlight, Apple-style
 *   swipe-left reveal with minimalist outline trash removal, silky 120Hz finger-locked
 *   drag-to-reorder on the rightmost three-bar handle (unified across sections with synchronous
 *   optimistic reordering, edge auto-scrolling, and spring drop settle), tappable playback
 *   history, and vertical top/bottom `BlendMode.DstIn` edge fade mask.
 */
@Composable
internal fun NowPlayingQueueView(
    playbackState: PlaybackUiState,
    recentHistory: ImmutableList<Song>,
    showHistorySection: Boolean,
    onToggleHistory: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeatMode: () -> Unit,
    onToggleAutoplay: () -> Unit,
    onSkipToQueueIndex: (Int) -> Unit,
    onRemoveQueueItem: (String) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onPlayHistorySong: ((Song) -> Unit)? = null,
    remoteSync: QueueRemoteSyncConfig = QueueRemoteSyncConfig(),
    horizontalPadding: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberAmHaptics()
    val density = LocalDensity.current
    val motionConfig = LocalAmMotionConfig.current
    val coroutineScope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    RegisterAutomationScrollContainer(containerId = "player.queue", listState = listState)
    val swipeCoordinator = rememberQueueSwipeCoordinator()
    val horizontalMetrics = remember(horizontalPadding) { computeQueueHorizontalMetrics(horizontalPadding) }

    val revealWidthPx = with(density) { QueueSwipeRevealMath.REVEAL_WIDTH_DP.dp.toPx() }
    val maxOverswipePx = with(density) { QueueSwipeRevealMath.MAX_OVERSWIPE_DP.dp.toPx() }
    val minAutoDeleteThresholdPx = with(density) {
        QueueSwipeRevealMath.AUTO_DELETE_MIN_THRESHOLD_DP.dp.toPx()
    }
    val maxAutoDeleteExtraTravelPx = with(density) {
        QueueSwipeRevealMath.AUTO_DELETE_EXTRA_TRAVEL_DP.dp.toPx()
    }
    val maxInitialVelocityPxPerSec = with(density) {
        QueueSwipeRevealMath.MAX_INITIAL_SPRING_VELOCITY_DP_PER_SEC.dp.toPx()
    }

    LaunchedEffect(listState.isScrollInProgress) { if (listState.isScrollInProgress) swipeCoordinator.closeAll() }

    val snapshot = playbackState.queueSnapshot
    val minMoveIndex = (snapshot.currentIndex + 1).coerceAtLeast(0)
    val baseUpcoming = remember(snapshot.items, minMoveIndex) {
        if (minMoveIndex <= snapshot.items.lastIndex) {
            snapshot.items.subList(minMoveIndex, snapshot.items.size)
        } else {
            emptyList()
        }
    }
    val baseUpcomingIds = remember(baseUpcoming) { baseUpcoming.map { it.queueItemId } }

    // Synchronous local optimistic order during drag (and briefly while the single atomic commit
    // propagates through PlaybackEngine) so sibling displacement runs at 120Hz with zero async
    // lag, zero stale-index corruption, and zero 1-frame snap-back flicker on drop.
    var optimisticUpcoming by remember { mutableStateOf<List<PlaybackQueueItem>?>(null) }
    var draggedItemId by remember { mutableStateOf<String?>(null) }
    var dragStartAbsoluteIndex by remember { mutableIntStateOf(-1) }
    var dragCurrentAbsoluteIndex by remember { mutableIntStateOf(-1) }
    var dragVisualTopPx by remember { mutableFloatStateOf(0f) }
    var dragHasValidAnchor by remember { mutableStateOf(false) }
    var settlingItemId by remember { mutableStateOf<String?>(null) }
    val settleOffsetY = remember { Animatable(0f) }

    // Clear post-drop optimistic cache as soon as the real snapshot updates, or cancel active drag
    // if the queue advances / mutates externally (e.g., current track finishes).
    LaunchedEffect(snapshot.currentIndex, baseUpcomingIds) {
        swipeCoordinator.pruneMissing(baseUpcomingIds)
        val activeId = draggedItemId
        if (activeId == null) {
            optimisticUpcoming = null
        } else if (activeId !in baseUpcomingIds) {
            draggedItemId = null
            dragHasValidAnchor = false
            optimisticUpcoming = null
        }
    }
    LaunchedEffect(optimisticUpcoming, draggedItemId) {
        if (draggedItemId == null && optimisticUpcoming != null) {
            delay(450L)
            if (draggedItemId == null) {
                optimisticUpcoming = null
            }
        }
    }

    val effectiveUpcoming = optimisticUpcoming ?: baseUpcoming
    val upcomingCount = effectiveUpcoming.size
    val hasUpcoming = upcomingCount > 0
    val maxMoveIndex = (minMoveIndex + effectiveUpcoming.lastIndex).coerceAtLeast(minMoveIndex)

    val indexByQueueItemId = remember(effectiveUpcoming, minMoveIndex) {
        HashMap<String, Int>(effectiveUpcoming.size * 2).apply {
            effectiveUpcoming.forEachIndexed { localIdx, item ->
                put(item.queueItemId, minMoveIndex + localIdx)
            }
        }
    }

    val context = LocalContext.current
    val displayEntries = remember(effectiveUpcoming, minMoveIndex, draggedItemId, settlingItemId, context) {
        buildUnifiedQueueEntries(
            context = context,
            upcoming = effectiveUpcoming,
            minMoveIndex = minMoveIndex,
            draggedItemId = draggedItemId ?: settlingItemId,
        )
    }

    val latestBaseUpcoming by rememberUpdatedState(baseUpcoming)
    val latestEffectiveUpcoming by rememberUpdatedState(effectiveUpcoming)
    val latestIndexById by rememberUpdatedState(indexByQueueItemId)
    val latestMinMove by rememberUpdatedState(minMoveIndex)
    val latestMaxMove by rememberUpdatedState(maxMoveIndex)
    val latestOnMove by rememberUpdatedState(onMoveQueueItem)

    fun tryPerformLiveSwap(activeId: String) {
        if (!dragHasValidAnchor) return
        val visibleSlots = buildVisibleQueueSlots(listState, latestIndexById)
        val decision = QueueDragReorderMath.findSwapTargetByVisualTop(
            draggedItemId = activeId,
            draggedVisualTopPx = dragVisualTopPx,
            visibleSlots = visibleSlots,
            minMoveIndex = latestMinMove,
            maxMoveIndex = latestMaxMove,
        ) ?: return

        val fromLocal = decision.fromAbsoluteIndex - latestMinMove
        val toLocal = decision.toAbsoluteIndex - latestMinMove
        val currentList = optimisticUpcoming ?: latestEffectiveUpcoming
        val updated = QueueDragReorderMath.applyOptimisticMove(currentList, fromLocal, toLocal)
        if (updated !== currentList) {
            optimisticUpcoming = updated
            dragCurrentAbsoluteIndex = decision.toAbsoluteIndex
            haptics.segmentTick()
        }
    }

    // Smooth 60/120Hz edge auto-scroll when dragging a track near the top or bottom viewport edge.
    val edgeZonePx = with(density) { 64.dp.toPx() }
    val maxAutoScrollPxPerSec = with(density) { 520.dp.toPx() }
    LaunchedEffect(draggedItemId) {
        val activeId = draggedItemId ?: return@LaunchedEffect
        var lastFrameNanos = 0L
        while (draggedItemId == activeId) {
            val nowNanos = withFrameNanos { it }
            val dtSec = if (lastFrameNanos == 0L) {
                0f
            } else {
                ((nowNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
            }
            lastFrameNanos = nowNanos
            if (dtSec <= 0f || !dragHasValidAnchor) continue

            val layoutInfo = listState.layoutInfo
            val activeInfo = layoutInfo.visibleItemsInfo.firstOrNull {
                it.key == "$QUEUE_ITEM_KEY_PREFIX$activeId"
            } ?: continue
            val visualTop = dragVisualTopPx
            val visualBottom = visualTop + activeInfo.size
            val velocityPxPerSec = QueueDragReorderMath.computeAutoScrollVelocityPxPerSec(
                draggedVisualTopPx = visualTop,
                draggedVisualBottomPx = visualBottom,
                viewportStartPx = layoutInfo.viewportStartOffset.toFloat(),
                viewportEndPx = layoutInfo.viewportEndOffset.toFloat(),
                edgeZonePx = edgeZonePx,
                maxSpeedPxPerSec = maxAutoScrollPxPerSec,
            )
            if (abs(velocityPxPerSec) > 1f) {
                val consumed = listState.scrollBy(velocityPxPerSec * dtSec)
                if (abs(consumed) > 0.1f) {
                    // Finger stays stationary on screen while the list scrolls underneath,
                    // so dragVisualTopPx stays unchanged and live swap evaluates immediately.
                    tryPerformLiveSwap(activeId)
                }
            }
        }
    }

    val itemPlacementSpec = remember(motionConfig) {
        spring<IntOffset>(
            dampingRatio = 0.88f,
            stiffness = motionConfig.effectiveStiffness(520f),
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("now_playing_queue_panel"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = horizontalPadding).testTag("now_playing_queue_mode_bar"),
            horizontalArrangement = Arrangement.spacedBy(QueueModePillMetrics.PILL_SPACING_DP.dp),
        ) {
            QueueModeGlassPill(
                icon = AmIcons.Shuffle, iconSize = QueueModePillMetrics.ICON_SIZE_DP.dp,
                contentDescription = stringResource(if (playbackState.isShuffleEnabled) R.string.player_queue_shuffle_off else R.string.player_queue_shuffle_on),
                active = playbackState.isShuffleEnabled, testTag = "now_playing_shuffle",
                onClick = { swipeCoordinator.closeAll(); haptics.tick(); onToggleShuffle() },
                modifier = Modifier.weight(1f).automationTarget("player.queue.shuffle", AutomationTargetType.SWITCH, checked = playbackState.isShuffleEnabled, onClick = onToggleShuffle),
            )
            QueueModeGlassPill(
                icon = if (playbackState.repeatMode == RepeatMode.ONE) AmIcons.RepeatOne else AmIcons.Repeat,
                iconSize = QueueModePillMetrics.ICON_SIZE_DP.dp,
                contentDescription = stringResource(when (playbackState.repeatMode) { RepeatMode.OFF -> R.string.player_queue_repeat_off; RepeatMode.ALL -> R.string.player_queue_repeat_all; RepeatMode.ONE -> R.string.player_queue_repeat_one }),
                active = playbackState.repeatMode != RepeatMode.OFF, testTag = "now_playing_repeat", morphIcon = true,
                onClick = { swipeCoordinator.closeAll(); haptics.tick(); onCycleRepeatMode() },
                modifier = Modifier.weight(1f).automationTarget("player.queue.repeat", AutomationTargetType.BUTTON, value = playbackState.repeatMode.name.lowercase(), onClick = onCycleRepeatMode),
            )
            QueueModeGlassPill(
                icon = AmIcons.Infinity, iconSize = QueueModePillMetrics.INFINITY_ICON_SIZE_DP.dp,
                contentDescription = stringResource(if (playbackState.isAutoplayEnabled) R.string.player_queue_autoplay_off else R.string.player_queue_autoplay_on),
                active = playbackState.isAutoplayEnabled, testTag = "now_playing_autoplay",
                onClick = { swipeCoordinator.closeAll(); haptics.tick(); onToggleAutoplay() },
                modifier = Modifier.weight(1f).automationTarget("player.queue.autoplay", AutomationTargetType.SWITCH, checked = playbackState.isAutoplayEnabled, onClick = onToggleAutoplay),
            )
        }

        // Header row: left column gets weight(1f) + single-line ellipsis so long album/playlist
        // titles never squish the right-hand History pill into a vertical column.
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (upcomingCount > 0) {
                        stringResource(R.string.player_queue_continue_playing_count, upcomingCount)
                    } else {
                        stringResource(R.string.player_queue_continue_playing)
                    },
                    style = AmTheme.typography.headline.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                snapshot.sourceContext?.let { ctx ->
                    Text(
                        text = stringResource(R.string.player_queue_from_source, ctx.title),
                        style = AmTheme.typography.caption1,
                        color = Color.White.copy(alpha = 0.65f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val showCloudQueueButton = remoteSync.canSync && remoteSync.onSyncNow != null
            if (showCloudQueueButton || recentHistory.isNotEmpty()) {
                val onArtworkBlur = LocalLiquidGlassTuning.current.optics.onArtworkButton.blurRadius
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showCloudQueueButton) {
                        val cloudQueueLabel = stringResource(
                            if (remoteSync.isSyncing) R.string.cloud_queue_syncing else R.string.cloud_queue_sync_button,
                        )
                        val cloudQueueCd = stringResource(R.string.cloud_queue_sync_cd)
                        LiquidGlassButton(
                            onClick = {
                                if (!remoteSync.isSyncing) {
                                    swipeCoordinator.closeAll()
                                    haptics.tick()
                                    remoteSync.onSyncNow.invoke()
                                }
                            },
                            enabled = !remoteSync.isSyncing,
                            shape = AmShapes.Pill,
                            style = LiquidGlassStyle.ON_ARTWORK,
                            blurRadius = onArtworkBlur,
                            refractionHeight = 7.dp,
                            refractionAmount = 14.dp,
                            allowVerticalScrollYield = false,
                            contentDescription = cloudQueueCd,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                            minHeight = 28.dp,
                            modifier = Modifier.testTag("queue_cloud_sync_button"),
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Image(
                                    painter = rememberVectorPainter(WeiloMochiIcons.sync()),
                                    contentDescription = null,
                                    colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.88f)),
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = cloudQueueLabel,
                                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                                    color = Color.White.copy(alpha = 0.88f),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Clip,
                                )
                            }
                        }
                    }
                    if (recentHistory.isNotEmpty()) {
                        val historyLabel = if (showHistorySection) {
                            stringResource(R.string.player_queue_hide_history)
                        } else {
                            stringResource(R.string.player_queue_history_count_pill, recentHistory.size)
                        }
                        LiquidGlassButton(
                            onClick = {
                                swipeCoordinator.closeAll()
                                haptics.tick()
                                onToggleHistory()
                            },
                            shape = AmShapes.Pill,
                            style = LiquidGlassStyle.ON_ARTWORK,
                            blurRadius = onArtworkBlur,
                            refractionHeight = 7.dp,
                            refractionAmount = 14.dp,
                            allowVerticalScrollYield = false,
                            contentDescription = historyLabel,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
                            minHeight = 28.dp,
                            modifier = Modifier.testTag("queue_history_toggle")
                                .automationTarget("player.queue.history", AutomationTargetType.BUTTON, label = historyLabel, selected = showHistorySection, onClick = onToggleHistory),
                        ) {
                            Text(
                                text = historyLabel,
                                style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                                color = Color.White.copy(alpha = 0.88f),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Clip,
                            )
                        }
                    }
                }
            }
        }

        val prompt = remoteSync.prompt
        if (prompt != null && remoteSync.onAdoptPrompt != null && remoteSync.onDismissPrompt != null) {
            CloudQueueSyncBanner(
                prompt = prompt,
                onResume = { swipeCoordinator.closeAll(); remoteSync.onAdoptPrompt.invoke(prompt) },
                onDismiss = remoteSync.onDismissPrompt,
                modifier = Modifier.padding(horizontal = horizontalPadding),
                onArtworkGlass = true,
            )
        }

        val queueOverscroll = rememberMochiOverscrollEffect()
        CompositionLocalProvider(LocalQueueHorizontalMetrics provides horizontalMetrics) {
            LazyColumn(
                state = listState,
                userScrollEnabled = draggedItemId == null,
                overscrollEffect = if (draggedItemId != null) null else queueOverscroll,
                modifier = Modifier.weight(1f).fillMaxWidth().mochiScrollFadeMask(listState, extent = 28.dp).testTag("now_playing_queue_list"),
                contentPadding = PaddingValues(start = horizontalMetrics.listHorizontalPadding, end = horizontalMetrics.listHorizontalPadding, top = 4.dp, bottom = 24.dp),
            ) {
            if (showHistorySection && recentHistory.isNotEmpty()) {
                item(key = "history_hdr", contentType = "queue_header") {
                    QueueSectionLabel(
                        title = stringResource(R.string.player_queue_history_header, recentHistory.size),
                        modifier = Modifier.animateItem(placementSpec = itemPlacementSpec),
                    )
                }
                val displayedHistory = recentHistory.take(12)
                itemsIndexed(
                    items = displayedHistory,
                    key = { idx, s -> "hist_${idx}_${s.id}" },
                    contentType = { _, _ -> "queue_history" },
                ) { idx, song ->
                    QueueHistoryRow(
                        song = song,
                        showDivider = idx < displayedHistory.lastIndex,
                        onClick = {
                            if (swipeCoordinator.hasOpenRow) {
                                swipeCoordinator.closeAll()
                                return@QueueHistoryRow
                            }
                            haptics.tick()
                            val queueHistoryIdx = snapshot.items.indexOfFirst {
                                it.song.id == song.id && it.song.serverId == song.serverId
                            }
                            if (queueHistoryIdx >= 0) {
                                onSkipToQueueIndex(queueHistoryIdx)
                            } else {
                                onPlayHistorySong?.invoke(song)
                            }
                        },
                        modifier = Modifier.animateItem(placementSpec = itemPlacementSpec),
                    )
                }
            }

            // Single unified `items` block for all upcoming sections (Priority, Continuation,
            // Autoplay) + section headers so dragging a track across section boundaries NEVER
            // disposes its composable or cancels its drag gesture.
            items(
                items = displayEntries,
                key = { it.key },
                contentType = { it.contentType },
            ) { entry ->
                when (entry) {
                    is QueueDisplayEntry.Header -> {
                        QueueSectionLabel(
                            title = entry.title,
                            modifier = Modifier.animateItem(placementSpec = itemPlacementSpec),
                        )
                    }

                    is QueueDisplayEntry.Track -> {
                        val item = entry.item
                        val isDraggingThis = draggedItemId == item.queueItemId
                        val isSettlingThis = settlingItemId == item.queueItemId && !isDraggingThis
                        QueueTrackRow(
                            item = item,
                            absoluteIndex = entry.absoluteIndex,
                            minMoveIndex = minMoveIndex,
                            rowTestTag = entry.rowTestTag,
                            showDivider = entry.showDivider,
                            hideDividerForDrag = entry.hideDividerForDrag,
                            isDragging = isDraggingThis,
                            isAnyRowDragging = draggedItemId != null,
                            isElevated = isDraggingThis || isSettlingThis,
                            isSwipeOpen = swipeCoordinator.isItemOpen(item.queueItemId),
                            revealWidthPx = revealWidthPx,
                            maxOverswipePx = maxOverswipePx,
                            minAutoDeleteThresholdPx = minAutoDeleteThresholdPx,
                            maxAutoDeleteExtraTravelPx = maxAutoDeleteExtraTravelPx,
                            maxInitialVelocityPxPerSec = maxInitialVelocityPxPerSec,
                            onAutoDeleteThresholdChanged = { armed ->
                                if (armed) {
                                    haptics.segmentTick()
                                }
                            },
                            translationYProvider = {
                                when {
                                    isDraggingThis && dragHasValidAnchor -> {
                                        val currentOffset = listState.layoutInfo.visibleItemsInfo
                                            .firstOrNull { it.key == entry.key }
                                            ?.offset
                                            ?.toFloat()
                                        if (currentOffset != null) {
                                            dragVisualTopPx - currentOffset
                                        } else {
                                            0f
                                        }
                                    }
                                    isSettlingThis -> settleOffsetY.value
                                    else -> 0f
                                }
                            },
                            onClick = {
                                if (swipeCoordinator.hasOpenRow) {
                                    swipeCoordinator.closeAll()
                                } else if (draggedItemId == null && entry.absoluteIndex >= 0) {
                                    onSkipToQueueIndex(entry.absoluteIndex)
                                }
                            },
                            onSwipeStart = {
                                swipeCoordinator.onSwipeStart(item.queueItemId)
                            },
                            onSwipeSettled = { snappedOpen ->
                                if (snappedOpen) {
                                    haptics.segmentTick()
                                }
                                swipeCoordinator.onSwipeSettled(item.queueItemId, snappedOpen)
                            },
                            onBumpUp = {
                                swipeCoordinator.closeAll()
                                val currentIdx = latestIndexById[item.queueItemId] ?: return@QueueTrackRow
                                if (currentIdx > latestMinMove) {
                                    haptics.segmentTick()
                                    latestOnMove(currentIdx, currentIdx - 1)
                                }
                            },
                            onDragStart = {
                                swipeCoordinator.closeAll()
                                val startIdx = latestIndexById[item.queueItemId] ?: return@QueueTrackRow
                                val itemInfo = listState.layoutInfo.visibleItemsInfo
                                    .firstOrNull { it.key == entry.key }
                                settlingItemId = null
                                optimisticUpcoming = latestBaseUpcoming
                                dragStartAbsoluteIndex = startIdx
                                dragCurrentAbsoluteIndex = startIdx
                                dragVisualTopPx = itemInfo?.offset?.toFloat() ?: 0f
                                dragHasValidAnchor = itemInfo != null
                                draggedItemId = item.queueItemId
                                haptics.longPress()
                            },
                            onDragDelta = { deltaY ->
                                if (draggedItemId == item.queueItemId) {
                                    val layoutInfo = listState.layoutInfo
                                    val itemInfo = layoutInfo.visibleItemsInfo
                                        .firstOrNull { it.key == entry.key }
                                    if (!dragHasValidAnchor && itemInfo != null) {
                                        dragVisualTopPx = itemInfo.offset.toFloat()
                                        dragHasValidAnchor = true
                                    }
                                    if (dragHasValidAnchor) {
                                        val rowH = (itemInfo?.size ?: 120).toFloat()
                                        val minTop = layoutInfo.viewportStartOffset.toFloat() - rowH * 0.15f
                                        val maxTop = (layoutInfo.viewportEndOffset.toFloat() - rowH * 0.85f)
                                            .coerceAtLeast(minTop)
                                        dragVisualTopPx = (dragVisualTopPx + deltaY).coerceIn(minTop, maxTop)
                                        tryPerformLiveSwap(item.queueItemId)
                                    }
                                }
                            },
                            onDragEnd = {
                                if (draggedItemId == item.queueItemId) {
                                    val currentOffset = listState.layoutInfo.visibleItemsInfo
                                        .firstOrNull { it.key == entry.key }
                                        ?.offset
                                        ?.toFloat()
                                    val residual = if (dragHasValidAnchor && currentOffset != null) {
                                        dragVisualTopPx - currentOffset
                                    } else {
                                        0f
                                    }
                                    val fromAbs = dragStartAbsoluteIndex
                                    val toAbs = dragCurrentAbsoluteIndex

                                    draggedItemId = null
                                    dragHasValidAnchor = false
                                    dragStartAbsoluteIndex = -1
                                    dragCurrentAbsoluteIndex = -1

                                    if (fromAbs >= latestMinMove && toAbs >= latestMinMove && fromAbs != toAbs) {
                                        // Commit the single atomic reorder to PlaybackEngine while keeping
                                        // `optimisticUpcoming` visible until the real snapshot arrives.
                                        latestOnMove(fromAbs, toAbs)
                                    } else {
                                        optimisticUpcoming = null
                                    }

                                    if (abs(residual) > 0.5f) {
                                        settlingItemId = item.queueItemId
                                        coroutineScope.launch {
                                            settleOffsetY.snapTo(residual)
                                            settleOffsetY.animateTo(
                                                targetValue = 0f,
                                                animationSpec = spring(
                                                    dampingRatio = 0.86f,
                                                    stiffness = motionConfig.effectiveStiffness(520f),
                                                ),
                                            )
                                            if (settlingItemId == item.queueItemId) {
                                                settlingItemId = null
                                            }
                                        }
                                    }
                                }
                            },
                            onRemove = {
                                haptics.confirm()
                                swipeCoordinator.onItemDeleted(item.queueItemId)
                                onRemoveQueueItem(item.queueItemId)
                            },
                            modifier = (
                                if (isDraggingThis || isSettlingThis) {
                                    Modifier.zIndex(20f)
                                } else {
                                    Modifier.animateItem(placementSpec = itemPlacementSpec)
                                }
                                ).automationTarget(
                                id = "player.queue.item",
                                type = AutomationTargetType.BUTTON,
                                label = item.song.title,
                                dataId = item.song.id,
                                entryId = item.song.id,
                                occurrence = entry.absoluteIndex,
                                selected = entry.absoluteIndex == snapshot.currentIndex,
                                onClick = {
                                    if (swipeCoordinator.hasOpenRow) {
                                        swipeCoordinator.closeAll()
                                    } else if (draggedItemId == null && entry.absoluteIndex >= 0) {
                                        onSkipToQueueIndex(entry.absoluteIndex)
                                    }
                                },
                            ),
                        )
                    }
                }
            }

            if (!hasUpcoming) {
                item(key = "queue_empty", contentType = "queue_empty") {
                    Text(
                        text = stringResource(
                            if (playbackState.isAutoplayEnabled) {
                                R.string.player_queue_empty_autoplay_on
                            } else {
                                R.string.player_queue_empty_autoplay_off
                            },
                        ),
                        style = AmTheme.typography.subhead,
                        color = Color.White.copy(alpha = 0.64f),
                        modifier = Modifier.padding(horizontal = horizontalMetrics.rowBleed, vertical = 20.dp),
                    )
                }
            }
        }
        }
    }
}

private fun buildUnifiedQueueEntries(
    context: Context,
    upcoming: List<PlaybackQueueItem>,
    minMoveIndex: Int,
    draggedItemId: String?,
): List<QueueDisplayEntry> {
    if (upcoming.isEmpty()) return emptyList()
    val priority = ArrayList<Pair<Int, PlaybackQueueItem>>()
    val continuation = ArrayList<Pair<Int, PlaybackQueueItem>>()
    val autoplay = ArrayList<Pair<Int, PlaybackQueueItem>>()

    upcoming.forEachIndexed { localIdx, item ->
        val absIdx = minMoveIndex + localIdx
        when (item.section) {
            QueueSection.UP_NEXT_PRIORITY -> priority.add(absIdx to item)
            QueueSection.AUTOPLAY -> autoplay.add(absIdx to item)
            else -> continuation.add(absIdx to item)
        }
    }

    val entries = ArrayList<QueueDisplayEntry>(upcoming.size + 3)
    if (priority.isNotEmpty()) {
        entries.add(
            QueueDisplayEntry.Header(
                key = "priority_hdr",
                title = context.getString(R.string.player_queue_section_priority, priority.size),
            ),
        )
        priority.forEachIndexed { idx, (absIdx, item) ->
            val nextId = priority.getOrNull(idx + 1)?.second?.queueItemId
            entries.add(
                QueueDisplayEntry.Track(
                    item = item,
                    absoluteIndex = absIdx,
                    rowTestTag = "queue_priority_${idx}_${item.song.id}",
                    showDivider = idx < priority.lastIndex,
                    hideDividerForDrag = draggedItemId != null && (
                        draggedItemId == item.queueItemId || draggedItemId == nextId
                    ),
                ),
            )
        }
    }
    if (continuation.isNotEmpty()) {
        entries.add(
            QueueDisplayEntry.Header(
                key = "cont_hdr",
                title = context.getString(R.string.player_queue_section_continuation, continuation.size),
            ),
        )
        continuation.forEachIndexed { idx, (absIdx, item) ->
            val nextId = continuation.getOrNull(idx + 1)?.second?.queueItemId
            entries.add(
                QueueDisplayEntry.Track(
                    item = item,
                    absoluteIndex = absIdx,
                    rowTestTag = "queue_item_${item.queueItemId}",
                    showDivider = idx < continuation.lastIndex,
                    hideDividerForDrag = draggedItemId != null && (
                        draggedItemId == item.queueItemId || draggedItemId == nextId
                    ),
                ),
            )
        }
    }
    if (autoplay.isNotEmpty()) {
        entries.add(
            QueueDisplayEntry.Header(
                key = "auto_hdr",
                title = context.getString(R.string.player_queue_section_autoplay, autoplay.size),
            ),
        )
        autoplay.forEachIndexed { idx, (absIdx, item) ->
            val nextId = autoplay.getOrNull(idx + 1)?.second?.queueItemId
            entries.add(
                QueueDisplayEntry.Track(
                    item = item,
                    absoluteIndex = absIdx,
                    rowTestTag = "queue_autoplay_${item.song.id}",
                    showDivider = idx < autoplay.lastIndex,
                    hideDividerForDrag = draggedItemId != null && (
                        draggedItemId == item.queueItemId || draggedItemId == nextId
                    ),
                ),
            )
        }
    }
    return entries
}

private fun buildVisibleQueueSlots(
    listState: LazyListState,
    indexById: Map<String, Int>,
): List<QueueDragReorderMath.VisibleQueueSlot> =
    listState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
        val rawKey = info.key as? String ?: return@mapNotNull null
        if (!rawKey.startsWith(QUEUE_ITEM_KEY_PREFIX)) return@mapNotNull null
        val queueItemId = rawKey.removePrefix(QUEUE_ITEM_KEY_PREFIX)
        val absIndex = indexById[queueItemId] ?: return@mapNotNull null
        QueueDragReorderMath.VisibleQueueSlot(
            queueItemId = queueItemId,
            absoluteIndex = absIndex,
            topPx = info.offset,
            heightPx = info.size,
        )
    }

@Composable
private fun QueueHistoryRow(
    song: Song,
    showDivider: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val rowInteraction = remember { MutableInteractionSource() }
    val pressIndication = amTrackRowPressIndication(tint = Color.White, alpha = 0.12f)
    val horizontalMetrics = LocalQueueHorizontalMetrics.current

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AmHardwareShapes.SearchField)
                .clickable(
                    interactionSource = rowInteraction,
                    indication = pressIndication,
                    onClick = onClick,
                )
                .padding(horizontal = horizontalMetrics.rowBleed, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AmCoverArtwork(
                request = SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240),
                contentDescription = song.title,
                shape = AmShapes.ArtworkThumb,
                modifier = Modifier.size(44.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = song.title,
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                    color = Color.White.copy(alpha = 0.84f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = song.displayArtist,
                    style = AmTheme.typography.caption1,
                    color = Color.White.copy(alpha = 0.56f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (showDivider) {
            AmHairlineDivider(
                startIndent = horizontalMetrics.historyDividerStartIndent,
                endIndent = horizontalMetrics.historyDividerEndIndent,
                color = Color.White.copy(alpha = 0.09f),
            )
        }
    }
}

@Composable
private fun QueueTrackRow(
    item: PlaybackQueueItem,
    absoluteIndex: Int,
    minMoveIndex: Int,
    rowTestTag: String,
    showDivider: Boolean,
    hideDividerForDrag: Boolean,
    isDragging: Boolean,
    isAnyRowDragging: Boolean,
    isElevated: Boolean,
    isSwipeOpen: Boolean,
    revealWidthPx: Float,
    maxOverswipePx: Float,
    minAutoDeleteThresholdPx: Float,
    maxAutoDeleteExtraTravelPx: Float,
    maxInitialVelocityPxPerSec: Float,
    onAutoDeleteThresholdChanged: (armed: Boolean) -> Unit,
    translationYProvider: () -> Float,
    onClick: () -> Unit,
    onSwipeStart: () -> Unit,
    onSwipeSettled: (snappedOpen: Boolean) -> Unit,
    onBumpUp: () -> Unit,
    onDragStart: () -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motionConfig = LocalAmMotionConfig.current
    val viewConfig = LocalViewConfiguration.current
    val horizontalMetrics = LocalQueueHorizontalMetrics.current
    val rowInteraction = remember { MutableInteractionSource() }
    val pressIndication = amTrackRowPressIndication(tint = Color.White, alpha = 0.12f)
    var rowWidthPx by remember(item.queueItemId) { mutableFloatStateOf(0f) }
    val autoDeleteThresholdPx = QueueSwipeRevealMath.resolveAutoDeleteThresholdPx(rowWidthPx, minAutoDeleteThresholdPx)
    val swipeRowState = rememberQueueSwipeRowState(item.queueItemId, isSwipeOpen, revealWidthPx)
    var removeDispatched by remember(item.queueItemId) { mutableStateOf(false) }
    val latestOnRemove by rememberUpdatedState(onRemove)
    val dispatchRemoveOnce: () -> Unit = { if (!removeDispatched) { removeDispatched = true; latestOnRemove() } }

    val latestOnBumpUp by rememberUpdatedState(onBumpUp)
    val latestOnDragStart by rememberUpdatedState(onDragStart)
    val latestOnDragDelta by rememberUpdatedState(onDragDelta)
    val latestOnDragEnd by rememberUpdatedState(onDragEnd)

    val dragProgressState = animateFloatAsState(
        targetValue = if (isDragging) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.86f,
            stiffness = motionConfig.effectiveStiffness(480f),
        ),
        label = "queue_drag_progress",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { size ->
                rowWidthPx = size.width.toFloat()
            }
            .graphicsLayer {
                translationY = translationYProvider()
                val liftScale = 1f + 0.025f * dragProgressState.value
                scaleX = liftScale
                scaleY = liftScale
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clipToBounds(),
        ) {
            QueueSwipeTrashRevealLayer(
                itemKey = item.queueItemId,
                revealWidthPx = revealWidthPx,
                maxOverswipePx = maxOverswipePx,
                autoDeleteThresholdPx = autoDeleteThresholdPx,
                offsetProvider = { swipeRowState.currentOffsetPx() },
                onDelete = dispatchRemoveOnce,
                modifier = Modifier.matchParentSize(),
            )

            val removeFromQueueLabel = stringResource(R.string.player_queue_remove)
            val dragToReorderDesc = stringResource(R.string.player_queue_drag_to_reorder)
            val moveUpLabel = stringResource(R.string.player_queue_move_up)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        val currentX = swipeRowState.currentOffsetPx()
                        translationX = currentX
                        val fadeStart = autoDeleteThresholdPx * 1.2f
                        val dismissSpan = (rowWidthPx - fadeStart).coerceAtLeast(1f)
                        alpha = if (-currentX > fadeStart && rowWidthPx > 0f) {
                            (1f - ((-currentX - fadeStart) / dismissSpan)).coerceIn(0f, 1f)
                        } else {
                            1f
                        }
                    }
                    .testTag(rowTestTag)
                    .semantics {
                        customActions = listOf(
                            CustomAccessibilityAction(label = removeFromQueueLabel) { dispatchRemoveOnce(); true },
                        )
                    }
                    .clip(AmHardwareShapes.SearchField)
                    .drawWithCache {
                        val strokeWidthPx = NOW_PLAYING_QUEUE_OUTLINE_STROKE_DP.dp.toPx()
                        val halfStrokePx = strokeWidthPx * 0.5f
                        val insetSize = Size(
                            width = (size.width - strokeWidthPx).coerceAtLeast(0f),
                            height = (size.height - strokeWidthPx).coerceAtLeast(0f),
                        )
                        val outline = AmHardwareShapes.SearchField.createOutline(insetSize, layoutDirection, this)
                        val borderStroke = Stroke(width = strokeWidthPx)
                        onDrawWithContent {
                            val p = dragProgressState.value
                            val surfaceAlpha = 0.18f * p
                            if (surfaceAlpha > 0.001f) drawRect(Color.White.copy(alpha = surfaceAlpha))
                            drawContent()
                            val borderAlpha = 0.22f * p
                            if (borderAlpha > 0.005f) {
                                translate(left = halfStrokePx, top = halfStrokePx) {
                                    drawOutline(outline = outline, color = Color.White.copy(alpha = borderAlpha), style = borderStroke)
                                }
                            }
                        }
                    }
                    .clickable(
                        interactionSource = rowInteraction,
                        indication = pressIndication,
                        onClick = onClick,
                    )
                    .queueHorizontalSwipeGesture(
                        itemKey = item.queueItemId,
                        enabled = !isDragging && !isAnyRowDragging,
                        autoDeleteThresholdPx = autoDeleteThresholdPx,
                        maxExtraTravelPx = maxAutoDeleteExtraTravelPx,
                        rowWidthPx = rowWidthPx,
                        maxInitialVelocityPxPerSec = maxInitialVelocityPxPerSec,
                        rowState = swipeRowState,
                        onSwipeStart = onSwipeStart,
                        onAutoDeleteThresholdChanged = onAutoDeleteThresholdChanged,
                        onAutoDeleteTriggered = dispatchRemoveOnce,
                        onSwipeSettled = onSwipeSettled,
                    )
                    .padding(start = horizontalMetrics.rowBleed, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AmCoverArtwork(
                    request = SubsonicCoverRequest.from(item.song, CoverArtTier.THUMBNAIL_240),
                    contentDescription = item.song.title,
                    shape = AmShapes.ArtworkThumb,
                    modifier = Modifier.size(48.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.song.title,
                        style = AmTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(1.dp))
                    Text(
                        text = item.song.displayArtist,
                        style = AmTheme.typography.subhead.copy(fontSize = 13.sp),
                        color = Color.White.copy(alpha = 0.65f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // Rightmost three-bar drag handle:
                // 1. Keyed ONLY by stable `item.queueItemId` inside a unified LazyColumn `items` block
                //    so cross-section reordering never disposes or cancels the gesture.
                // 2. Consumes `down` immediately so parent sheet collapse, LazyColumn scroll, horizontal
                //    swipe-to-delete, and row press-ripple never compete with handle dragging, while
                //    single-tap still bumps up.
                val dragTouchSlopPx = (viewConfig.touchSlop * 0.30f).coerceIn(4f, 10f)
                Box(
                    modifier = Modifier
                        .size(width = 40.dp, height = 44.dp)
                        .testTag("queue_drag_${item.song.id}")
                        .semantics {
                            role = Role.Button
                            contentDescription = dragToReorderDesc
                            if (absoluteIndex > minMoveIndex) {
                                onClick(label = moveUpLabel) {
                                    latestOnBumpUp()
                                    true
                                }
                            }
                        }
                        .pointerInput(item.queueItemId) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                down.consume()
                                var dragStarted = false
                                var totalTravelY = 0f
                                var pointerId = down.id

                                try {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == pointerId }
                                            ?: event.changes.firstOrNull()
                                            ?: break
                                        pointerId = change.id
                                        if (!change.pressed) {
                                            change.consume()
                                            if (!dragStarted) {
                                                latestOnBumpUp()
                                            }
                                            break
                                        }
                                        // Convert local delta back to exact root screen pixels (compensating liftScale).
                                        val dy = change.positionChange().y * (1f + 0.025f * dragProgressState.value)
                                        change.consume()
                                        if (!dragStarted) {
                                            totalTravelY += dy
                                            if (abs(totalTravelY) >= dragTouchSlopPx) {
                                                dragStarted = true
                                                latestOnDragStart()
                                                latestOnDragDelta(totalTravelY)
                                            }
                                        } else if (dy != 0f) {
                                            latestOnDragDelta(dy)
                                        }
                                    }
                                } finally {
                                    if (dragStarted) {
                                        latestOnDragEnd()
                                    }
                                }
                            }
                        },
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Image(
                        painter = rememberVectorPainter(AmIcons.DragHandle),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(Color.White),
                        modifier = Modifier
                            .padding(end = horizontalMetrics.rowBleed)
                            .size(21.dp)
                            .graphicsLayer {
                                alpha = 0.58f + 0.38f * dragProgressState.value
                            },
                    )
                }
            }
        }
        if (showDivider) {
            AmHairlineDivider(
                startIndent = horizontalMetrics.trackDividerStartIndent,
                endIndent = horizontalMetrics.trackDividerEndIndent,
                color = if (hideDividerForDrag || isDragging || isElevated) {
                    Color.Transparent
                } else {
                    Color.White.copy(alpha = 0.12f)
                },
            )
        }
    }
}

@Composable
private fun QueueModeGlassPill(
    icon: ImageVector,
    iconSize: Dp,
    contentDescription: String,
    active: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    morphIcon: Boolean = false,
) {
    val contentTint by animateColorAsState(
        targetValue = if (active) Color(0xFF16161B) else Color.White.copy(alpha = 0.92f),
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
        label = "queue_pill_fg",
    )

    val onArtworkBlur = LocalLiquidGlassTuning.current.optics.onArtworkButton.blurRadius
    LiquidGlassButton(
        onClick = onClick,
        shape = AmShapes.Pill,
        style = if (active) LiquidGlassStyle.PROMINENT_LIGHT else LiquidGlassStyle.ON_ARTWORK,
        tintColor = if (active) Color.White else Color.White.copy(alpha = 0.16f),
        blurRadius = onArtworkBlur,
        refractionHeight = 10.dp,
        refractionAmount = 20.dp,
        allowVerticalScrollYield = false,
        contentDescription = contentDescription,
        contentPadding = PaddingValues(0.dp),
        minHeight = QueueModePillMetrics.PILL_HEIGHT_DP.dp,
        modifier = modifier
            .height(QueueModePillMetrics.PILL_HEIGHT_DP.dp)
            .testTag(testTag),
    ) {
        if (morphIcon) {
            MochiMorphIcon(
                icon = icon,
                tint = contentTint,
                size = iconSize,
                modifier = Modifier.mochiBounce(trigger = active, depth = 0.14f),
            )
        } else {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(contentTint),
                modifier = Modifier
                    .size(iconSize)
                    .mochiBounce(trigger = active, depth = 0.16f),
            )
        }
    }
}

@Composable
private fun QueueSectionLabel(
    title: String,
    modifier: Modifier = Modifier,
) {
    val rowBleed = LocalQueueHorizontalMetrics.current.rowBleed
    Text(
        text = title,
        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
        color = Color.White.copy(alpha = 0.60f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(start = rowBleed, end = rowBleed, top = 8.dp, bottom = 4.dp),
    )
}
