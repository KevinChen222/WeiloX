package com.amplayer.navidrome.ui.album

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.ui.AlbumMetadataFormatter
import com.amplayer.navidrome.ui.player.NowPlayingIcons
import ui.feice.mochi.basic.Text

internal val ALBUM_HERO_METADATA_TOP_SPACING = 5.dp
internal val ALBUM_HERO_METADATA_MIN_HEIGHT = 14.dp
internal val ALBUM_HERO_METADATA_DOT_GAP = 5.5.dp
internal val ALBUM_HERO_METADATA_LINE_SPACING = 3.dp
internal const val ALBUM_HERO_METADATA_MIDDOT = "\u00B7"

/**
 * Reserves the metadata row slot while songs are still loading (`!hasSongs`) or whenever any
 * metadata chip (genre, year, quality badge) is present, preventing Play/Shuffle vertical jumps
 * on cold entry.
 */
internal fun shouldReserveAlbumHeroMetadataSlot(
    hasSongs: Boolean,
    hasGenre: Boolean,
    hasYear: Boolean,
    hasQualityBadges: Boolean,
): Boolean = !hasSongs || hasGenre || hasYear || hasQualityBadges

/**
 * Pure line-wrapping planner for the album hero metadata row. Groups atomic units onto centered
 * lines so icon+label pairs never break mid-unit and middot separators appear strictly between
 * adjacent units on the same line (never leading or trailing).
 */
internal fun computeAlbumHeroMetadataLines(
    itemWidths: IntArray,
    dotWidth: Int,
    dotGapPx: Int,
    maxWidth: Int,
): List<List<Int>> {
    if (itemWidths.isEmpty()) return emptyList()
    if (maxWidth <= 0) return listOf(itemWidths.indices.toList())
    val safeDotSpan = (dotGapPx.coerceAtLeast(0) * 2) + dotWidth.coerceAtLeast(0)
    val lines = ArrayList<List<Int>>(2)
    var currentLine = ArrayList<Int>(itemWidths.size)
    var currentWidth = 0
    for (index in itemWidths.indices) {
        val w = itemWidths[index].coerceAtLeast(0)
        if (currentLine.isEmpty()) {
            currentLine.add(index)
            currentWidth = w
        } else if (currentWidth + safeDotSpan + w <= maxWidth) {
            currentLine.add(index)
            currentWidth += safeDotSpan + w
        } else {
            lines.add(currentLine)
            currentLine = ArrayList<Int>(itemWidths.size - index)
            currentLine.add(index)
            currentWidth = w
        }
    }
    if (currentLine.isNotEmpty()) {
        lines.add(currentLine)
    }
    return lines
}

@Composable
internal fun AlbumHeroMetadataRowSlot(
    hasSongs: Boolean,
    genreLabel: String?,
    yearLabel: String?,
    qualityItems: List<Pair<AudioQualityBadge, String>>,
    metaInk: Color,
) {
    val hasQualityBadges = qualityItems.isNotEmpty()
    val hasMetadataContent = genreLabel != null || yearLabel != null || hasQualityBadges
    if (
        !shouldReserveAlbumHeroMetadataSlot(
            hasSongs = hasSongs,
            hasGenre = genreLabel != null,
            hasYear = yearLabel != null,
            hasQualityBadges = hasQualityBadges,
        )
    ) {
        return
    }
    Spacer(modifier = Modifier.height(ALBUM_HERO_METADATA_TOP_SPACING))
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ALBUM_HERO_METADATA_MIN_HEIGHT),
        contentAlignment = Alignment.Center,
    ) {
        if (hasMetadataContent) {
            val metaStyle = AmTheme.typography.caption1.copy(
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            val metadataSummary = remember(genreLabel, yearLabel, qualityItems) {
                buildList {
                    genreLabel?.let(::add)
                    yearLabel?.let(::add)
                    qualityItems.forEach { (_, label) -> add(label) }
                }.joinToString(AlbumMetadataFormatter.METADATA_DOT_SEPARATOR)
            }
            val atomicUnits = buildList<@Composable () -> Unit> {
                if (genreLabel != null) {
                    add {
                        Text(
                            text = genreLabel,
                            style = metaStyle,
                            color = metaInk,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (yearLabel != null) {
                    add {
                        Text(
                            text = yearLabel,
                            style = metaStyle,
                            color = metaInk,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                qualityItems.forEach { (badge, qualityLabel) ->
                    add {
                        AlbumHeroQualityUnit(
                            badge = badge,
                            qualityLabel = qualityLabel,
                            metaStyle = metaStyle,
                            metaInk = metaInk,
                        )
                    }
                }
            }
            AlbumHeroMetadataWrapLayout(
                units = atomicUnits,
                dotContent = {
                    Text(
                        text = ALBUM_HERO_METADATA_MIDDOT,
                        style = metaStyle,
                        color = metaInk,
                        maxLines = 1,
                        softWrap = false,
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("album_detail_metadata")
                    .automationTarget(
                        id = "library.album.detail.metadata",
                        type = AutomationTargetType.SECTION,
                        label = metadataSummary,
                        value = metadataSummary,
                        interactive = false,
                    ),
            )
        }
    }
}

@Composable
private fun AlbumHeroQualityUnit(
    badge: AudioQualityBadge,
    qualityLabel: String,
    metaStyle: androidx.compose.ui.text.TextStyle,
    metaInk: Color,
) {
    when {
        badge is AudioQualityBadge.DolbyAtmos -> {
            val fontScale = LocalDensity.current.fontScale
            val atmosMetrics = remember(fontScale) {
                NowPlayingIcons.computeDolbyAtmosWordmarkMetrics(
                    referenceFontSizeSp = 11.0f,
                    fontScale = fontScale,
                    heightToFontRatio = 1.07f,
                    extraBaselineBiasFraction = 0.035f,
                )
            }
            Image(
                painter = rememberVectorPainter(NowPlayingIcons.DolbyAtmosWordmark),
                contentDescription = qualityLabel,
                colorFilter = ColorFilter.tint(metaInk),
                modifier = Modifier
                    .size(width = atmosMetrics.widthDp.dp, height = atmosMetrics.heightDp.dp)
                    .offset(y = atmosMetrics.verticalOffsetDp.dp),
            )
        }

        badge.isLossless -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painter = rememberVectorPainter(NowPlayingIcons.Lossless),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(metaInk),
                    modifier = Modifier.size(width = 16.dp, height = 8.5.dp),
                )
                Spacer(modifier = Modifier.width(3.dp))
                Text(
                    text = qualityLabel,
                    style = metaStyle,
                    color = metaInk,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        else -> Text(
            text = qualityLabel,
            style = metaStyle,
            color = metaInk,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun AlbumHeroMetadataWrapLayout(
    units: List<@Composable () -> Unit>,
    dotContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dotGap: Dp = ALBUM_HERO_METADATA_DOT_GAP,
    lineSpacing: Dp = ALBUM_HERO_METADATA_LINE_SPACING,
) {
    if (units.isEmpty()) return
    Layout(
        content = {
            units.forEachIndexed { index, unit ->
                unit()
                if (index < units.lastIndex) {
                    dotContent()
                }
            }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val unitCount = units.size
        val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val unitPlaceables = arrayOfNulls<Placeable>(unitCount)
        val dotPlaceables = arrayOfNulls<Placeable>((unitCount - 1).coerceAtLeast(0))
        val unitWidths = IntArray(unitCount)
        var measurableIdx = 0
        for (i in 0 until unitCount) {
            val p = measurables[measurableIdx++].measure(childConstraints)
            unitPlaceables[i] = p
            unitWidths[i] = p.width
            if (i < unitCount - 1) {
                dotPlaceables[i] = measurables[measurableIdx++].measure(childConstraints)
            }
        }
        val dotGapPx = dotGap.roundToPx()
        val lineSpacingPx = lineSpacing.roundToPx()
        val dotWidth = dotPlaceables.firstOrNull()?.width ?: 0
        val dotHeight = dotPlaceables.firstOrNull()?.height ?: 0
        val maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else Int.MAX_VALUE
        val lines = computeAlbumHeroMetadataLines(
            itemWidths = unitWidths,
            dotWidth = dotWidth,
            dotGapPx = dotGapPx,
            maxWidth = maxWidth,
        )
        val lineWidths = IntArray(lines.size)
        val lineHeights = IntArray(lines.size)
        var widestLine = 0
        var totalHeight = 0
        lines.forEachIndexed { lineIdx, line ->
            var w = 0
            var h = if (line.size > 1) dotHeight else 0
            line.forEachIndexed { pos, unitIdx ->
                val p = unitPlaceables[unitIdx]!!
                w += p.width
                if (p.height > h) h = p.height
                if (pos < line.lastIndex) {
                    w += dotGapPx * 2 + (dotPlaceables[unitIdx]?.width ?: dotWidth)
                }
            }
            lineWidths[lineIdx] = w
            lineHeights[lineIdx] = h
            if (w > widestLine) widestLine = w
            totalHeight += h
            if (lineIdx > 0) totalHeight += lineSpacingPx
        }
        val layoutWidth = if (constraints.hasBoundedWidth) {
            constraints.maxWidth
        } else {
            widestLine.coerceIn(constraints.minWidth, constraints.maxWidth)
        }
        val layoutHeight = totalHeight.coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(layoutWidth, layoutHeight) {
            var y = 0
            lines.forEachIndexed { lineIdx, line ->
                val lineHeight = lineHeights[lineIdx]
                var x = ((layoutWidth - lineWidths[lineIdx]) / 2).coerceAtLeast(0)
                line.forEachIndexed { pos, unitIdx ->
                    val p = unitPlaceables[unitIdx]!!
                    p.placeRelative(x = x, y = y + (lineHeight - p.height) / 2)
                    x += p.width
                    if (pos < line.lastIndex) {
                        x += dotGapPx
                        val dot = dotPlaceables[unitIdx]
                        if (dot != null) {
                            dot.placeRelative(x = x, y = y + (lineHeight - dot.height) / 2)
                            x += dot.width
                        }
                        x += dotGapPx
                    }
                }
                y += lineHeight + lineSpacingPx
            }
        }
    }
}
