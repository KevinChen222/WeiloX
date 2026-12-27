package com.amplayer.navidrome.core.lyrics.share

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.automation.AutomationTargetHookSpec
import com.amplayer.navidrome.core.designsystem.automation.RegisterAutomationScrollHook
import com.amplayer.navidrome.core.designsystem.automation.automationTargetHook
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.amConcentricInnerRadius
import com.amplayer.navidrome.core.designsystem.theme.amConcentricShape
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiContract
import com.amplayer.navidrome.core.lyrics.ui.LyricsWordLineBreak
import com.amplayer.navidrome.core.model.LyricLine
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.shape.mochiBorder

private val SharePreviewCardPadding = 18.dp
private val SharePreviewArtworkRadius = amConcentricInnerRadius(
    outer = AmShapes.FloatingSheetCardRadius,
    inset = SharePreviewCardPadding,
)
private val ShareSelectorListPadding = 10.dp
private val ShareSelectorRowShape by lazy(LazyThreadSafetyMode.PUBLICATION) {
    amConcentricShape(
        outer = AmShapes.FloatingSheetCardRadius,
        inset = ShareSelectorListPadding,
    )
}

/**
 * Live Apple Music poster card preview rendered inside [LyricsShareCardSheet].
 */
@Composable
internal fun LyricsShareCardPreview(
    model: LyricsShareCardModel,
    coverRequest: SubsonicCoverRequest?,
    modifier: Modifier = Modifier,
    fontFamily: FontFamily = FontFamily.Default,
) {
    val isLight = model.theme == LyricsShareCardTheme.FLUID_LIGHT
    val primaryColor = if (isLight) Color(0xFF121216) else Color.White
    val secondaryColor = if (isLight) Color(0xB3121216) else Color.White.copy(alpha = 0.72f)
    val footerColor = if (isLight) Color(0x80121216) else Color(0x80FFFFFF)
    val anchors = model.palette.fluidAnchors
    val bgBrush = when (model.theme) {
        LyricsShareCardTheme.FLUID_DARK -> Brush.linearGradient(
            listOf(
                anchors.getOrElse(0) { Color(0xFF2B1D26) },
                anchors.getOrElse(1) { Color(0xFF1F1C2A) },
                anchors.getOrElse(2) { Color(0xFF332028) },
            ),
        )
        LyricsShareCardTheme.FLUID_LIGHT -> Brush.linearGradient(
            listOf(Color(0xFFF3EEF5), Color(0xFFEAEFF7), Color(0xFFF6ECF1)),
        )
        LyricsShareCardTheme.OBSIDIAN -> Brush.linearGradient(
            listOf(Color(0xFF16161B), Color(0xFF0A0A0D)),
        )
    }

    Column(
        modifier = modifier
            .weiloCardPressFeedback(
                shape = AmShapes.FloatingSheetCard,
                scale = 0.985f,
                follow = 2.dp,
            )
            .clip(AmShapes.FloatingSheetCard)
            .background(bgBrush)
            .mochiBorder(0.5.dp, Color.White.copy(alpha = 0.22f), AmShapes.FloatingSheetCard)
            .padding(SharePreviewCardPadding),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AmCoverArtwork(
                request = coverRequest,
                contentDescription = model.songTitle,
                cornerRadius = SharePreviewArtworkRadius,
                modifier = Modifier.size(44.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = model.songTitle,
                    color = primaryColor,
                    fontSize = 15.sp,
                    fontFamily = fontFamily,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = model.artistName,
                    color = secondaryColor,
                    fontSize = 12.sp,
                    fontFamily = fontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            for (line in model.selectedLines.take(4)) {
                Text(
                    text = line.text,
                    color = primaryColor,
                    style = TextStyle(
                        fontFamily = fontFamily,
                        fontSize = 18.sp,
                        lineHeight = 24.sp,
                        fontWeight = FontWeight.Bold,
                        lineBreak = LyricsWordLineBreak,
                        hyphens = Hyphens.None,
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (model.includeTranslation && !line.translation.isNullOrBlank()) {
                    Text(
                        text = line.translation!!,
                        color = secondaryColor,
                        style = TextStyle(
                            fontFamily = fontFamily,
                            fontSize = 12.sp,
                            lineBreak = LyricsWordLineBreak,
                            hyphens = Hyphens.None,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
            if (model.selectedLines.size > 4) {
                Text(
                    text = androidx.compose.ui.res.stringResource(
                        com.amplayer.navidrome.core.lyrics.ui.R.string.lyrics_share_preview_more_lines,
                        model.selectedLines.size,
                    ),
                    color = secondaryColor,
                    fontSize = 11.sp,
                    fontFamily = fontFamily,
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        LyricsShareBrandFooter(
            isLight = isLight,
            textColor = footerColor,
            fontFamily = fontFamily,
        )
    }
}

/**
 * Scrollable contiguous 1..6 lyric line selector list for [LyricsShareCardSheet].
 */
@Composable
internal fun LyricsShareLineSelectorList(
    lines: ImmutableList<LyricLine>,
    selectionStart: Int,
    selectionEnd: Int,
    includeTranslation: Boolean,
    onLineTap: (Int) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    fontFamily: FontFamily = FontFamily.Default,
) {
    RegisterAutomationScrollHook("player.lyrics.share.selector", listState = listState)
    WeiloMochiListCard(
        modifier = modifier.fillMaxWidth(),
        showDividers = false,
        animateHeight = false,
        onDarkGlass = true,
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .clip(AmShapes.FloatingSheetCard)
                .testTag("lyrics_share_selector_list")
                .automationTargetHook(
                    AutomationTargetHookSpec(
                        id = "player.lyrics.share.selector",
                        role = "list",
                        interactive = false,
                    ),
                ),
            contentPadding = PaddingValues(ShareSelectorListPadding),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            itemsIndexed(
                items = lines,
                key = { idx, line -> "share_${idx}_${line.startTimeMs}" },
            ) { index, line ->
                val isSelected = index in selectionStart..selectionEnd
                val rowInteraction = remember { MutableInteractionSource() }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ShareSelectorRowShape)
                        .background(if (isSelected) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f))
                        .mochiBorder(
                            width = if (isSelected) 1.dp else 0.5.dp,
                            color = if (isSelected) Color.White.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.10f),
                            shape = ShareSelectorRowShape,
                        )
                        .weiloTrackRowPressFeedback(
                            shape = ShareSelectorRowShape,
                            interactionSource = rowInteraction,
                            tint = Color.White,
                            alpha = 0.14f,
                        )
                        .clickable(
                            interactionSource = rowInteraction,
                            indication = null,
                        ) { onLineTap(index) }
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                        .testTag("lyrics_share_line_$index")
                        .automationTargetHook(
                            AutomationTargetHookSpec(
                                id = "player.lyrics.share.line",
                                role = "button",
                                label = line.text,
                                dataId = index.toString(),
                                entryId = index.toString(),
                                occurrence = index + 1,
                                selected = isSelected,
                                onClick = { onLineTap(index) },
                            ),
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = line.text,
                            color = if (isSelected) Color.White else Color.White.copy(alpha = 0.72f),
                            style = TextStyle(
                                fontFamily = fontFamily,
                                fontSize = 15.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                lineBreak = LyricsWordLineBreak,
                                hyphens = Hyphens.None,
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (includeTranslation && !line.translation.isNullOrBlank()) {
                            Text(
                                text = line.translation!!,
                                color = Color.White.copy(alpha = 0.50f),
                                style = TextStyle(
                                    fontFamily = fontFamily,
                                    fontSize = 12.sp,
                                    lineBreak = LyricsWordLineBreak,
                                    hyphens = Hyphens.None,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Pure contiguous 1..[maxLines] selection state transition for share card lines.
 */
internal fun updateContiguousSelection(
    start: Int,
    end: Int,
    tapped: Int,
    maxLines: Int = LyricsUiContract.MAX_SHARE_LINES,
): Pair<Int, Int> {
    if (start < 0 || end < start) return tapped to tapped
    if (tapped == start && start == end) return start to end
    if (tapped == start) return (start + 1) to end
    if (tapped == end) return start to (end - 1)
    if (tapped == start - 1 && (end - tapped + 1) <= maxLines) return tapped to end
    if (tapped == end + 1 && (tapped - start + 1) <= maxLines) return start to tapped
    return tapped to tapped
}

internal fun isSelectableShareLine(line: LyricLine): Boolean =
    !line.isInterlude && line.text.isNotBlank()

/**
 * Maps an exact index from [trackLines] (which may include interludes or blank lines) to the
 * corresponding index in the filtered selectable lyrics list without text matching.
 */
internal fun resolveInitialSelectableLineIndex(
    trackLines: List<LyricLine>,
    initialTrackLineIndex: Int?,
): Int {
    if (trackLines.isEmpty()) return -1
    val selectableTrackIndices = ArrayList<Int>(trackLines.size)
    for (i in trackLines.indices) {
        if (isSelectableShareLine(trackLines[i])) {
            selectableTrackIndices.add(i)
        }
    }
    if (selectableTrackIndices.isEmpty()) return -1
    if (initialTrackLineIndex == null) return 0
    if (initialTrackLineIndex <= selectableTrackIndices.first()) return 0
    if (initialTrackLineIndex >= selectableTrackIndices.last()) return selectableTrackIndices.lastIndex

    val exact = selectableTrackIndices.binarySearch(initialTrackLineIndex)
    if (exact >= 0) return exact
    val nextSelectable = -exact - 1
    return nextSelectable.coerceIn(0, selectableTrackIndices.lastIndex)
}

internal data class LyricsShareScrollTarget(
    val index: Int,
    val scrollOffsetPx: Int,
)

/**
 * Initial first visible index for `rememberLazyListState` so the target line is already near the
 * viewport on the first frame before layout measurements arrive.
 */
internal fun computeInitialSelectorScrollIndex(
    targetIndex: Int,
    itemCount: Int,
    contextLinesAbove: Int = 1,
): Int {
    if (itemCount <= 0 || targetIndex <= 0) return 0
    return (targetIndex - contextLinesAbove.coerceAtLeast(0)).coerceIn(0, itemCount - 1)
}

/**
 * Computes the `LazyListState.scrollToItem(index, scrollOffset)` target that centers [targetIndex]
 * vertically in the viewport (keeping adjacent lines visible for multi-line selection), with safe
 * clamping for boundary indices and unmeasured viewports.
 */
internal fun computeSelectorScrollTarget(
    targetIndex: Int,
    itemCount: Int,
    viewportHeightPx: Int,
    estimatedItemHeightPx: Int,
    contextLinesAbove: Int = 1,
): LyricsShareScrollTarget {
    if (itemCount <= 0 || targetIndex <= 0) {
        return LyricsShareScrollTarget(index = 0, scrollOffsetPx = 0)
    }
    val clampedTarget = targetIndex.coerceIn(0, itemCount - 1)
    if (viewportHeightPx <= 0) {
        return LyricsShareScrollTarget(
            index = computeInitialSelectorScrollIndex(clampedTarget, itemCount, contextLinesAbove),
            scrollOffsetPx = 0,
        )
    }
    val effectiveItemHeight = estimatedItemHeightPx.coerceIn(0, viewportHeightPx)
    val centeredOffsetPx = -((viewportHeightPx - effectiveItemHeight) / 2).coerceAtLeast(0)
    return LyricsShareScrollTarget(
        index = clampedTarget,
        scrollOffsetPx = centeredOffsetPx,
    )
}
