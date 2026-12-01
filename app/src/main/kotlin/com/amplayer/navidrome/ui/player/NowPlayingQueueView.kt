package com.amplayer.navidrome.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackUiState
import kotlinx.collections.immutable.ImmutableList

/**
 * Embedded MeiloX-style Up Next & History queue panel (`M4.8`):
 * - 4 high-contrast translucent pill toggles (`Shuffle / Repeat / ∞ Autoplay / Crossfade`).
 * - Borderless `48dp` artwork track rows with iOS full-bleed press highlight, vector drag handle,
 *   and vertical top/bottom `BlendMode.DstIn` edge fade mask.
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
    modifier: Modifier = Modifier,
) {
    val haptics = rememberAmHaptics()
    val snapshot = playbackState.queueSnapshot
    val priorityUpcoming = snapshot.priorityUpNextItems
    val continuationUpcoming = snapshot.continuationItems
    val autoplayUpcoming = snapshot.autoplayItems
    val hasUpcoming = priorityUpcoming.isNotEmpty() || continuationUpcoming.isNotEmpty() || autoplayUpcoming.isNotEmpty()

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

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "继续播放",
                    style = AmTheme.typography.headline.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                )
                snapshot.sourceContext?.let { ctx ->
                    Text(
                        text = "来自 ${ctx.title}",
                        style = AmTheme.typography.caption1,
                        color = Color.White.copy(alpha = 0.65f),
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
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                    minHeight = 28.dp,
                    modifier = Modifier.testTag("queue_history_toggle"),
                ) {
                    Text(
                        text = historyLabel,
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White.copy(alpha = 0.85f),
                    )
                }
            }
        }

        LazyColumn(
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
                    QueueSectionLabel("播放历史")
                }
                itemsIndexed(
                    items = recentHistory.take(6),
                    key = { idx, s -> "hist_${idx}_${s.id}" },
                ) { _, song ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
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
                                style = AmTheme.typography.subhead,
                                color = Color.White.copy(alpha = 0.78f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = song.displayArtist,
                                style = AmTheme.typography.caption1,
                                color = Color.White.copy(alpha = 0.55f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            if (priorityUpcoming.isNotEmpty()) {
                item(key = "priority_hdr") {
                    QueueSectionLabel("插播队列（下一首 / 最后播放）")
                }
                itemsIndexed(
                    items = priorityUpcoming,
                    key = { _, item -> "prio_${item.queueItemId}" },
                ) { idx, item ->
                    val absoluteIndex = snapshot.items.indexOfFirst { it.queueItemId == item.queueItemId }
                    QueueTrackRow(
                        item = item,
                        absoluteIndex = absoluteIndex,
                        minMoveIndex = (snapshot.currentIndex + 1).coerceAtLeast(0),
                        maxMoveIndex = (snapshot.items.lastIndex).coerceAtLeast(0),
                        rowTestTag = "queue_priority_${idx}_${item.song.id}",
                        showDivider = idx < priorityUpcoming.lastIndex,
                        onClick = {
                            if (absoluteIndex >= 0) onSkipToQueueIndex(absoluteIndex)
                        },
                        onMove = onMoveQueueItem,
                        onRemove = { onRemoveQueueItem(item.queueItemId) },
                    )
                }
            }

            if (continuationUpcoming.isNotEmpty()) {
                item(key = "cont_hdr") {
                    QueueSectionLabel("队列延续")
                }
                itemsIndexed(
                    items = continuationUpcoming,
                    key = { _, item -> "cont_${item.queueItemId}" },
                ) { idx, item ->
                    val absoluteIndex = snapshot.items.indexOfFirst { it.queueItemId == item.queueItemId }
                    QueueTrackRow(
                        item = item,
                        absoluteIndex = absoluteIndex,
                        minMoveIndex = (snapshot.currentIndex + 1).coerceAtLeast(0),
                        maxMoveIndex = (snapshot.items.lastIndex).coerceAtLeast(0),
                        rowTestTag = "queue_item_${item.queueItemId}",
                        showDivider = idx < continuationUpcoming.lastIndex,
                        onClick = {
                            if (absoluteIndex >= 0) onSkipToQueueIndex(absoluteIndex)
                        },
                        onMove = onMoveQueueItem,
                        onRemove = { onRemoveQueueItem(item.queueItemId) },
                    )
                }
            }

            if (autoplayUpcoming.isNotEmpty()) {
                item(key = "auto_hdr") {
                    QueueSectionLabel("∞ 相似歌曲自动播放")
                }
                itemsIndexed(
                    items = autoplayUpcoming,
                    key = { _, item -> "auto_${item.queueItemId}" },
                ) { idx, item ->
                    val absoluteIndex = snapshot.items.indexOfFirst { it.queueItemId == item.queueItemId }
                    QueueTrackRow(
                        item = item,
                        absoluteIndex = absoluteIndex,
                        minMoveIndex = (snapshot.currentIndex + 1).coerceAtLeast(0),
                        maxMoveIndex = (snapshot.items.lastIndex).coerceAtLeast(0),
                        rowTestTag = "queue_autoplay_${item.song.id}",
                        showDivider = idx < autoplayUpcoming.lastIndex,
                        onClick = {
                            if (absoluteIndex >= 0) onSkipToQueueIndex(absoluteIndex)
                        },
                        onMove = onMoveQueueItem,
                        onRemove = { onRemoveQueueItem(item.queueItemId) },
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

@Composable
private fun QueueTrackRow(
    item: PlaybackQueueItem,
    absoluteIndex: Int,
    minMoveIndex: Int,
    maxMoveIndex: Int,
    rowTestTag: String,
    showDivider: Boolean,
    onClick: () -> Unit,
    onMove: (Int, Int) -> Unit,
    onRemove: () -> Unit,
) {
    val haptics = rememberAmHaptics()
    val density = LocalDensity.current
    val stepThresholdPx = with(density) { 42.dp.toPx() }
    var dragAccumulator by remember { mutableFloatStateOf(0f) }
    val rowInteraction = remember { MutableInteractionSource() }
    val pressIndication = amTrackRowPressIndication(tint = Color.White, alpha = 0.12f)

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(rowTestTag)
                .clip(AmShapes.SearchField)
                .clickable(
                    interactionSource = rowInteraction,
                    indication = pressIndication,
                    onClick = onClick,
                )
                .padding(horizontal = 4.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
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
                    .testTag("queue_remove_${item.queueItemId}")
                    .clip(CircleShape)
                    .clickable {
                        haptics.tick()
                        onRemove()
                    }
                    .padding(6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(AmIcons.Close),
                    contentDescription = "从待播清单移除",
                    colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.56f)),
                    modifier = Modifier.size(14.dp),
                )
            }

            Box(
                modifier = Modifier
                    .size(width = 32.dp, height = 36.dp)
                    .testTag("queue_drag_${item.song.id}")
                    .semantics { contentDescription = "拖动调整顺序" }
                    .clickable(enabled = absoluteIndex > minMoveIndex) {
                        haptics.segmentTick()
                        onMove(absoluteIndex, absoluteIndex - 1)
                    }
                    .pointerInput(absoluteIndex, minMoveIndex, maxMoveIndex) {
                        detectVerticalDragGestures(
                            onDragStart = { dragAccumulator = 0f },
                            onVerticalDrag = { _, dragAmount ->
                                dragAccumulator += dragAmount
                                if (dragAccumulator <= -stepThresholdPx && absoluteIndex > minMoveIndex) {
                                    haptics.segmentTick()
                                    onMove(absoluteIndex, absoluteIndex - 1)
                                    dragAccumulator = 0f
                                } else if (dragAccumulator >= stepThresholdPx && absoluteIndex in 0 until maxMoveIndex) {
                                    haptics.segmentTick()
                                    onMove(absoluteIndex, absoluteIndex + 1)
                                    dragAccumulator = 0f
                                }
                            },
                            onDragEnd = { dragAccumulator = 0f },
                            onDragCancel = { dragAccumulator = 0f },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(AmIcons.DragHandle),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.56f)),
                    modifier = Modifier.size(20.dp),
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
private fun QueueSectionLabel(title: String) {
    Text(
        text = title,
        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
        color = Color.White.copy(alpha = 0.60f),
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
    )
}
