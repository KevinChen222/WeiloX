package com.amplayer.navidrome.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackUiState
import kotlin.math.abs
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.launch

private const val QUEUE_ITEM_KEY_PREFIX = "q_"

/**
 * Embedded Up Next & History queue panel (`M4.8`):
 * - 4 high-contrast translucent pill toggles (`Shuffle / Repeat / ∞ Autoplay / Crossfade`).
 * - Borderless `48dp` artwork track rows with iOS full-bleed press highlight, silky 120Hz
 *   drag-to-reorder on the rightmost three-bar handle with edge auto-scrolling and spring drop
 *   settle, tappable playback history, and vertical top/bottom `BlendMode.DstIn` edge fade mask.
 */
@Composable
internal fun NowPlayingQueueView(
    playbackState: PlaybackUiState,
    playbackSettings: PlaybackSettings,
    recentHistory: ImmutableList<Song>,
    showHistorySection: Boolean,
    onToggleHistory: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeatMode: () -> Unit,
    onToggleAutoplay: () -> Unit,
    onToggleCrossfade: () -> Unit,
    onSkipToQueueIndex: (Int) -> Unit,
    onRemoveQueueItem: (String) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onPlayHistorySong: ((Song) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberAmHaptics()
    val density = LocalDensity.current
    val motionConfig = LocalAmMotionConfig.current
    val coroutineScope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val snapshot = playbackState.queueSnapshot
    val priorityUpcoming = snapshot.priorityUpNextItems
    val continuationUpcoming = snapshot.continuationItems
    val autoplayUpcoming = snapshot.autoplayItems
    val upcomingCount = priorityUpcoming.size + continuationUpcoming.size + autoplayUpcoming.size
    val hasUpcoming = upcomingCount > 0

    val indexByQueueItemId = remember(snapshot.items) {
        HashMap<String, Int>(snapshot.items.size * 2).apply {
            snapshot.items.forEachIndexed { idx, item -> put(item.queueItemId, idx) }
        }
    }
    val minMoveIndex = (snapshot.currentIndex + 1).coerceAtLeast(0)
    val maxMoveIndex = snapshot.items.lastIndex.coerceAtLeast(0)

    val latestIndexById by rememberUpdatedState(indexByQueueItemId)
    val latestMinMove by rememberUpdatedState(minMoveIndex)
    val latestMaxMove by rememberUpdatedState(maxMoveIndex)
    val latestOnMove by rememberUpdatedState(onMoveQueueItem)

    var draggedItemId by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var settlingItemId by remember { mutableStateOf<String?>(null) }
    val settleOffsetY = remember { Animatable(0f) }

    fun tryPerformLiveSwap(activeId: String) {
        val visibleSlots = buildVisibleQueueSlots(listState, latestIndexById)
        val decision = QueueDragReorderMath.findSwapTarget(
            draggedItemId = activeId,
            dragOffsetY = dragOffsetY,
            visibleSlots = visibleSlots,
            minMoveIndex = latestMinMove,
            maxMoveIndex = latestMaxMove,
        ) ?: return
        dragOffsetY -= decision.layoutShiftPx.toFloat()
        haptics.segmentTick()
        latestOnMove(decision.fromAbsoluteIndex, decision.toAbsoluteIndex)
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
            if (dtSec <= 0f) continue

            val layoutInfo = listState.layoutInfo
            val activeInfo = layoutInfo.visibleItemsInfo.firstOrNull {
                it.key == "$QUEUE_ITEM_KEY_PREFIX$activeId"
            } ?: continue
            val visualTop = activeInfo.offset + dragOffsetY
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
                    dragOffsetY += consumed
                    tryPerformLiveSwap(activeId)
                }
            }
        }
    }

    // If the dragged item disappears from the queue externally (e.g. track finished), clean up cleanly.
    LaunchedEffect(draggedItemId, indexByQueueItemId) {
        val activeId = draggedItemId ?: return@LaunchedEffect
        if (activeId !in indexByQueueItemId) {
            draggedItemId = null
            dragOffsetY = 0f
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
            modifier = Modifier
                .fillMaxWidth()
                .testTag("now_playing_queue_mode_bar"),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            QueueModeGlassPill(
                icon = AmIcons.Shuffle,
                label = "随机",
                active = playbackState.isShuffleEnabled,
                testTag = "now_playing_shuffle",
                onClick = {
                    haptics.tick()
                    onToggleShuffle()
                },
                modifier = Modifier.weight(1f),
            )
            QueueModeGlassPill(
                icon = if (playbackState.repeatMode == RepeatMode.ONE) {
                    AmIcons.RepeatOne
                } else {
                    AmIcons.Repeat
                },
                label = when (playbackState.repeatMode) {
                    RepeatMode.OFF -> "循环"
                    RepeatMode.ALL -> "列表"
                    RepeatMode.ONE -> "单曲"
                },
                active = playbackState.repeatMode != RepeatMode.OFF,
                testTag = "now_playing_repeat",
                onClick = {
                    haptics.tick()
                    onCycleRepeatMode()
                },
                modifier = Modifier.weight(1f),
            )
            QueueModeGlassPill(
                icon = AmIcons.Infinity,
                label = "自动",
                active = playbackState.isAutoplayEnabled,
                testTag = "now_playing_autoplay",
                onClick = {
                    haptics.tick()
                    onToggleAutoplay()
                },
                modifier = Modifier.weight(1f),
            )
            QueueModeTextGlassPill(
                badge = if (playbackSettings.crossfadeDurationSec > 0) {
                    "${playbackSettings.crossfadeDurationSec}s"
                } else {
                    "淡入"
                },
                active = playbackSettings.crossfadeDurationSec > 0,
                testTag = "now_playing_crossfade_toggle",
                onClick = {
                    haptics.tick()
                    onToggleCrossfade()
                },
                modifier = Modifier.weight(1f),
            )
        }

        // Header row: left column gets weight(1f) + single-line ellipsis so long album/playlist
        // titles never squish the right-hand "播放历史 (N)" pill into a vertical column.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (upcomingCount > 0) "继续播放 · $upcomingCount" else "继续播放",
                    style = AmTheme.typography.headline.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                snapshot.sourceContext?.let { ctx ->
                    Text(
                        text = "来自 ${ctx.title}",
                        style = AmTheme.typography.caption1,
                        color = Color.White.copy(alpha = 0.65f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (recentHistory.isNotEmpty()) {
                val historyLabel = if (showHistorySection) "隐藏历史" else "播放历史 (${recentHistory.size})"
                LiquidGlassButton(
                    onClick = {
                        haptics.tick()
                        onToggleHistory()
                    },
                    shape = AmShapes.Pill,
                    style = LiquidGlassStyle.ON_ARTWORK,
                    blurRadius = 5.dp,
                    refractionHeight = 7.dp,
                    refractionAmount = 14.dp,
                    allowVerticalScrollYield = false,
                    contentDescription = historyLabel,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
                    minHeight = 28.dp,
                    modifier = Modifier.testTag("queue_history_toggle"),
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

        LazyColumn(
            state = listState,
            userScrollEnabled = draggedItemId == null,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithCache {
                    val topFadePx = 12.dp.toPx()
                    val bottomFadePx = 42.dp.toPx()
                    val topStop = (topFadePx / size.height.coerceAtLeast(1f)).coerceIn(0.01f, 0.14f)
                    val bottomStop = (1f - bottomFadePx / size.height.coerceAtLeast(1f)).coerceIn(0.68f, 0.99f)
                    val mask = Brush.verticalGradient(
                        0f to Color.Transparent,
                        topStop to Color.Black,
                        bottomStop to Color.Black,
                        1f to Color.Transparent,
                    )
                    onDrawWithContent {
                        drawContent()
                        drawRect(brush = mask, blendMode = BlendMode.DstIn)
                    }
                }
                .testTag("now_playing_queue_list"),
            contentPadding = PaddingValues(top = 2.dp, bottom = 24.dp),
        ) {
            if (showHistorySection && recentHistory.isNotEmpty()) {
                item(key = "history_hdr") {
                    QueueSectionLabel(
                        title = "播放历史 · ${recentHistory.size}",
                        modifier = Modifier.animateItem(placementSpec = itemPlacementSpec),
                    )
                }
                val displayedHistory = recentHistory.take(12)
                itemsIndexed(
                    items = displayedHistory,
                    key = { idx, s -> "hist_${idx}_${s.id}" },
                ) { idx, song ->
                    QueueHistoryRow(
                        song = song,
                        showDivider = idx < displayedHistory.lastIndex,
                        onClick = {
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

            if (priorityUpcoming.isNotEmpty()) {
                item(key = "priority_hdr") {
                    QueueSectionLabel(
                        title = "插播队列 · ${priorityUpcoming.size}",
                        modifier = Modifier.animateItem(placementSpec = itemPlacementSpec),
                    )
                }
                itemsIndexed(
                    items = priorityUpcoming,
                    key = { _, item -> "$QUEUE_ITEM_KEY_PREFIX${item.queueItemId}" },
                ) { idx, item ->
                    val isDraggingThis = draggedItemId == item.queueItemId
                    val isSettlingThis = settlingItemId == item.queueItemId && !isDraggingThis
                    val activeOffsetY = when {
                        isDraggingThis -> dragOffsetY
                        isSettlingThis -> settleOffsetY.value
                        else -> 0f
                    }
                    val absoluteIndex = indexByQueueItemId[item.queueItemId] ?: -1
                    QueueTrackRow(
                        item = item,
                        absoluteIndex = absoluteIndex,
                        minMoveIndex = minMoveIndex,
                        rowTestTag = "queue_priority_${idx}_${item.song.id}",
                        showDivider = idx < priorityUpcoming.lastIndex && !isDraggingThis,
                        isDragging = isDraggingThis,
                        isElevated = isDraggingThis || isSettlingThis,
                        dragTranslationY = activeOffsetY,
                        onClick = {
                            if (draggedItemId == null && absoluteIndex >= 0) {
                                onSkipToQueueIndex(absoluteIndex)
                            }
                        },
                        onBumpUp = {
                            val currentIdx = latestIndexById[item.queueItemId] ?: return@QueueTrackRow
                            if (currentIdx > latestMinMove) {
                                haptics.segmentTick()
                                latestOnMove(currentIdx, currentIdx - 1)
                            }
                        },
                        onDragStart = {
                            settlingItemId = null
                            draggedItemId = item.queueItemId
                            dragOffsetY = 0f
                            haptics.longPress()
                        },
                        onDragDelta = { deltaY ->
                            if (draggedItemId == item.queueItemId) {
                                dragOffsetY += deltaY
                                tryPerformLiveSwap(item.queueItemId)
                            }
                        },
                        onDragEnd = {
                            if (draggedItemId == item.queueItemId) {
                                val residual = dragOffsetY
                                draggedItemId = null
                                dragOffsetY = 0f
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
                        onRemove = { onRemoveQueueItem(item.queueItemId) },
                        modifier = if (isDraggingThis || isSettlingThis) {
                            Modifier.zIndex(10f)
                        } else {
                            Modifier.animateItem(placementSpec = itemPlacementSpec)
                        },
                    )
                }
            }

            if (continuationUpcoming.isNotEmpty()) {
                item(key = "cont_hdr") {
                    QueueSectionLabel(
                        title = "队列延续 · ${continuationUpcoming.size}",
                        modifier = Modifier.animateItem(placementSpec = itemPlacementSpec),
                    )
                }
                itemsIndexed(
                    items = continuationUpcoming,
                    key = { _, item -> "$QUEUE_ITEM_KEY_PREFIX${item.queueItemId}" },
                ) { idx, item ->
                    val isDraggingThis = draggedItemId == item.queueItemId
                    val isSettlingThis = settlingItemId == item.queueItemId && !isDraggingThis
                    val activeOffsetY = when {
                        isDraggingThis -> dragOffsetY
                        isSettlingThis -> settleOffsetY.value
                        else -> 0f
                    }
                    val absoluteIndex = indexByQueueItemId[item.queueItemId] ?: -1
                    QueueTrackRow(
                        item = item,
                        absoluteIndex = absoluteIndex,
                        minMoveIndex = minMoveIndex,
                        rowTestTag = "queue_item_${item.queueItemId}",
                        showDivider = idx < continuationUpcoming.lastIndex && !isDraggingThis,
                        isDragging = isDraggingThis,
                        isElevated = isDraggingThis || isSettlingThis,
                        dragTranslationY = activeOffsetY,
                        onClick = {
                            if (draggedItemId == null && absoluteIndex >= 0) {
                                onSkipToQueueIndex(absoluteIndex)
                            }
                        },
                        onBumpUp = {
                            val currentIdx = latestIndexById[item.queueItemId] ?: return@QueueTrackRow
                            if (currentIdx > latestMinMove) {
                                haptics.segmentTick()
                                latestOnMove(currentIdx, currentIdx - 1)
                            }
                        },
                        onDragStart = {
                            settlingItemId = null
                            draggedItemId = item.queueItemId
                            dragOffsetY = 0f
                            haptics.longPress()
                        },
                        onDragDelta = { deltaY ->
                            if (draggedItemId == item.queueItemId) {
                                dragOffsetY += deltaY
                                tryPerformLiveSwap(item.queueItemId)
                            }
                        },
                        onDragEnd = {
                            if (draggedItemId == item.queueItemId) {
                                val residual = dragOffsetY
                                draggedItemId = null
                                dragOffsetY = 0f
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
                        onRemove = { onRemoveQueueItem(item.queueItemId) },
                        modifier = if (isDraggingThis || isSettlingThis) {
                            Modifier.zIndex(10f)
                        } else {
                            Modifier.animateItem(placementSpec = itemPlacementSpec)
                        },
                    )
                }
            }

            if (autoplayUpcoming.isNotEmpty()) {
                item(key = "auto_hdr") {
                    QueueSectionLabel(
                        title = "∞ 相似歌曲自动播放 · ${autoplayUpcoming.size}",
                        modifier = Modifier.animateItem(placementSpec = itemPlacementSpec),
                    )
                }
                itemsIndexed(
                    items = autoplayUpcoming,
                    key = { _, item -> "$QUEUE_ITEM_KEY_PREFIX${item.queueItemId}" },
                ) { idx, item ->
                    val isDraggingThis = draggedItemId == item.queueItemId
                    val isSettlingThis = settlingItemId == item.queueItemId && !isDraggingThis
                    val activeOffsetY = when {
                        isDraggingThis -> dragOffsetY
                        isSettlingThis -> settleOffsetY.value
                        else -> 0f
                    }
                    val absoluteIndex = indexByQueueItemId[item.queueItemId] ?: -1
                    QueueTrackRow(
                        item = item,
                        absoluteIndex = absoluteIndex,
                        minMoveIndex = minMoveIndex,
                        rowTestTag = "queue_autoplay_${item.song.id}",
                        showDivider = idx < autoplayUpcoming.lastIndex && !isDraggingThis,
                        isDragging = isDraggingThis,
                        isElevated = isDraggingThis || isSettlingThis,
                        dragTranslationY = activeOffsetY,
                        onClick = {
                            if (draggedItemId == null && absoluteIndex >= 0) {
                                onSkipToQueueIndex(absoluteIndex)
                            }
                        },
                        onBumpUp = {
                            val currentIdx = latestIndexById[item.queueItemId] ?: return@QueueTrackRow
                            if (currentIdx > latestMinMove) {
                                haptics.segmentTick()
                                latestOnMove(currentIdx, currentIdx - 1)
                            }
                        },
                        onDragStart = {
                            settlingItemId = null
                            draggedItemId = item.queueItemId
                            dragOffsetY = 0f
                            haptics.longPress()
                        },
                        onDragDelta = { deltaY ->
                            if (draggedItemId == item.queueItemId) {
                                dragOffsetY += deltaY
                                tryPerformLiveSwap(item.queueItemId)
                            }
                        },
                        onDragEnd = {
                            if (draggedItemId == item.queueItemId) {
                                val residual = dragOffsetY
                                draggedItemId = null
                                dragOffsetY = 0f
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
                        onRemove = { onRemoveQueueItem(item.queueItemId) },
                        modifier = if (isDraggingThis || isSettlingThis) {
                            Modifier.zIndex(10f)
                        } else {
                            Modifier.animateItem(placementSpec = itemPlacementSpec)
                        },
                    )
                }
            }

            if (!hasUpcoming) {
                item(key = "queue_empty") {
                    Text(
                        text = if (playbackState.isAutoplayEnabled) {
                            "当前队列播放完毕后将自动续播相似曲目"
                        } else {
                            "待播清单为空，可点击上方 ∞ 开启相似歌曲自动续播"
                        },
                        style = AmTheme.typography.subhead,
                        color = Color.White.copy(alpha = 0.64f),
                        modifier = Modifier.padding(vertical = 20.dp),
                    )
                }
            }
        }
    }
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

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AmShapes.SearchField)
                .clickable(
                    interactionSource = rowInteraction,
                    indication = pressIndication,
                    onClick = onClick,
                )
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AmCoverArtwork(
                request = song.coverArtId?.let {
                    SubsonicCoverRequest(song.serverId, it, CoverArtTier.THUMBNAIL_240)
                },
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
                startIndent = 60.dp,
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
    isDragging: Boolean,
    isElevated: Boolean,
    dragTranslationY: Float,
    onClick: () -> Unit,
    onBumpUp: () -> Unit,
    onDragStart: () -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberAmHaptics()
    val motionConfig = LocalAmMotionConfig.current
    val viewConfig = LocalViewConfiguration.current
    val rowInteraction = remember { MutableInteractionSource() }
    val pressIndication = amTrackRowPressIndication(tint = Color.White, alpha = 0.12f)

    val latestOnBumpUp by rememberUpdatedState(onBumpUp)
    val latestOnDragStart by rememberUpdatedState(onDragStart)
    val latestOnDragDelta by rememberUpdatedState(onDragDelta)
    val latestOnDragEnd by rememberUpdatedState(onDragEnd)

    val liftScale by animateFloatAsState(
        targetValue = if (isDragging) 1.03f else 1f,
        animationSpec = spring(
            dampingRatio = 0.84f,
            stiffness = motionConfig.effectiveStiffness(480f),
        ),
        label = "queue_drag_lift_scale",
    )
    val dragSurfaceAlpha by animateFloatAsState(
        targetValue = if (isDragging) 0.16f else 0f,
        animationSpec = spring(
            dampingRatio = 0.90f,
            stiffness = motionConfig.effectiveStiffness(480f),
        ),
        label = "queue_drag_surface_alpha",
    )
    val handleTintAlpha by animateFloatAsState(
        targetValue = if (isDragging) 0.96f else 0.58f,
        animationSpec = spring(
            dampingRatio = 0.90f,
            stiffness = motionConfig.effectiveStiffness(480f),
        ),
        label = "queue_drag_handle_tint",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                translationY = dragTranslationY
                scaleX = liftScale
                scaleY = liftScale
                shadowElevation = if (isElevated) 14.dp.toPx() * (liftScale - 0.98f).coerceIn(0f, 1f) * 16f else 0f
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(rowTestTag)
                .clip(AmShapes.SearchField)
                .background(Color.White.copy(alpha = dragSurfaceAlpha))
                .clickable(
                    interactionSource = rowInteraction,
                    indication = pressIndication,
                    onClick = onClick,
                )
                .padding(horizontal = 4.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AmCoverArtwork(
                request = item.song.coverArtId?.let {
                    SubsonicCoverRequest(item.song.serverId, it, CoverArtTier.THUMBNAIL_240)
                },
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

            Box(
                modifier = Modifier
                    .size(34.dp)
                    .testTag("queue_remove_${item.queueItemId}")
                    .clip(CircleShape)
                    .clickable {
                        haptics.tick()
                        onRemove()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(AmIcons.Close),
                    contentDescription = "从待播清单移除",
                    colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.56f)),
                    modifier = Modifier.size(14.dp),
                )
            }

            // Rightmost three-bar drag handle: keyed ONLY by stable `item.queueItemId` so
            // reordering mid-drag never cancels the pointerInput coroutine. Immediately captures
            // vertical drag past a tight threshold while preserving single-tap bump-up for
            // accessibility / semantics.
            val dragTouchSlopPx = (viewConfig.touchSlop * 0.35f).coerceIn(4f, 12f)
            Box(
                modifier = Modifier
                    .size(width = 40.dp, height = 44.dp)
                    .testTag("queue_drag_${item.song.id}")
                    .semantics {
                        role = Role.Button
                        contentDescription = "拖动调整顺序"
                        if (absoluteIndex > minMoveIndex) {
                            onClick(label = "上移一位") {
                                latestOnBumpUp()
                                true
                            }
                        }
                    }
                    .pointerInput(item.queueItemId) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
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
                                        if (!dragStarted) {
                                            change.consume()
                                            latestOnBumpUp()
                                        }
                                        break
                                    }
                                    val dy = change.positionChange().y
                                    if (!dragStarted) {
                                        totalTravelY += dy
                                        if (abs(totalTravelY) >= dragTouchSlopPx) {
                                            dragStarted = true
                                            change.consume()
                                            latestOnDragStart()
                                            latestOnDragDelta(totalTravelY)
                                        }
                                    } else {
                                        change.consume()
                                        if (dy != 0f) {
                                            latestOnDragDelta(dy)
                                        }
                                    }
                                }
                            } finally {
                                if (dragStarted) {
                                    latestOnDragEnd()
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(AmIcons.DragHandle),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(Color.White.copy(alpha = handleTintAlpha)),
                    modifier = Modifier.size(21.dp),
                )
            }
        }
        if (showDivider) {
            AmHairlineDivider(
                startIndent = 64.dp,
                color = Color.White.copy(alpha = 0.12f),
            )
        }
    }
}

@Composable
private fun QueueModeGlassPill(
    icon: ImageVector,
    label: String,
    active: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val contentTint by animateColorAsState(
        targetValue = if (active) Color(0xFF16161B) else Color.White,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
        label = "queue_pill_fg",
    )

    LiquidGlassButton(
        onClick = onClick,
        shape = AmShapes.Pill,
        style = if (active) LiquidGlassStyle.PROMINENT_LIGHT else LiquidGlassStyle.ON_ARTWORK,
        tintColor = if (active) Color.White else Color.White.copy(alpha = 0.16f),
        blurRadius = 5.dp,
        refractionHeight = 10.dp,
        refractionAmount = 20.dp,
        allowVerticalScrollYield = false,
        contentDescription = label,
        contentPadding = PaddingValues(horizontal = 8.dp),
        minHeight = 42.dp,
        modifier = modifier
            .height(42.dp)
            .testTag(testTag),
    ) {
        Image(
            painter = rememberVectorPainter(icon),
            contentDescription = null,
            colorFilter = ColorFilter.tint(contentTint),
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
            color = contentTint,
            maxLines = 1,
        )
    }
}

@Composable
private fun QueueModeTextGlassPill(
    badge: String,
    active: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val contentTint by animateColorAsState(
        targetValue = if (active) Color(0xFF16161B) else Color.White,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
        label = "queue_text_pill_fg",
    )

    LiquidGlassButton(
        onClick = onClick,
        shape = AmShapes.Pill,
        style = if (active) LiquidGlassStyle.PROMINENT_LIGHT else LiquidGlassStyle.ON_ARTWORK,
        tintColor = if (active) Color.White else Color.White.copy(alpha = 0.16f),
        blurRadius = 5.dp,
        refractionHeight = 10.dp,
        refractionAmount = 20.dp,
        allowVerticalScrollYield = false,
        contentDescription = badge,
        contentPadding = PaddingValues(horizontal = 8.dp),
        minHeight = 42.dp,
        modifier = modifier
            .height(42.dp)
            .testTag(testTag),
    ) {
        Text(
            text = badge,
            style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
            color = contentTint,
            maxLines = 1,
        )
    }
}

@Composable
private fun QueueSectionLabel(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
        color = Color.White.copy(alpha = 0.60f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(top = 8.dp, bottom = 4.dp),
    )
}
