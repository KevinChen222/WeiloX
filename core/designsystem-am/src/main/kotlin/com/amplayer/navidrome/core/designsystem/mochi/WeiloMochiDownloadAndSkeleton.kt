package com.amplayer.navidrome.core.designsystem.mochi

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmHaptics
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiButtonGroup
import ui.feice.mochi.basic.MochiButtonGroupBehavior
import ui.feice.mochi.basic.MochiDownloadButton
import ui.feice.mochi.basic.MochiDownloadState
import ui.feice.mochi.basic.MochiSkeleton
import ui.feice.mochi.shape.MochiCapsule
import ui.feice.mochi.theme.MochiDefaults

/**
 * WeiloX-branded thin wrapper over [MochiDownloadButton] (App Store-style morphing capsule ->
 * waiting ring -> progress ring with stop square -> completed capsule).
 */
@Composable
fun WeiloMochiDownloadButton(
    state: MochiDownloadState,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    doneLabel: String = label,
    enabled: Boolean = true,
    contentDescription: String? = null,
    hapticOnClick: Boolean = false,
) {
    val view = LocalView.current
    val wrappedOnClick = remember(onClick, hapticOnClick, view) {
        {
            if (hapticOnClick) {
                AmHaptics.confirm(view)
            }
            onClick()
        }
    }
    val semanticsModifier = if (contentDescription != null) {
        modifier.semantics {
            this.contentDescription = contentDescription
        }
    } else {
        modifier
    }
    MochiDownloadButton(
        state = state,
        label = label,
        onClick = wrappedOnClick,
        modifier = semanticsModifier,
        doneLabel = doneLabel,
        enabled = enabled,
    )
}

/**
 * WeiloX-branded thin wrapper over [MochiButtonGroup] for opaque/tonal action pairs
 * (e.g. Play + Shuffle on detail headers). Do not mix `LiquidGlassButton` inside this group.
 */
@Composable
fun WeiloMochiButtonGroup(
    modifier: Modifier = Modifier,
    spacing: Dp = 8.dp,
    behavior: MochiButtonGroupBehavior = MochiButtonDefaults.groupBehavior(),
    content: @Composable RowScope.() -> Unit,
) {
    MochiButtonGroup(
        modifier = modifier,
        spacing = spacing,
        behavior = behavior,
        content = content,
    )
}

private val SkeletonTitleWidthFractions = floatArrayOf(0.62f, 0.48f, 0.72f, 0.54f, 0.66f, 0.44f)
private val SkeletonSubtitleWidthFractions = floatArrayOf(0.38f, 0.32f, 0.44f, 0.30f, 0.40f, 0.28f)
private val SkeletonAlbumTitleWidthFractions = floatArrayOf(0.76f, 0.62f, 0.68f, 0.56f, 0.72f, 0.60f)

/**
 * Reusable zero-jump track/search list loading placeholder built on [MochiSkeleton].
 * Shimmer stops automatically when [loading] becomes `false` or when unmounted from the list.
 */
@Composable
fun WeiloMochiTrackListSkeleton(
    modifier: Modifier = Modifier,
    loading: Boolean = true,
    rowCount: Int = 6,
    showRankSlot: Boolean = false,
    rankSlotWidth: Dp = 22.dp,
    leadingStartGutter: Dp = 0.dp,
    showArtwork: Boolean = true,
    artworkSize: Dp = 44.dp,
    artworkShape: Shape = AmShapes.ArtworkThumb,
    firstRowCircularArtwork: Boolean = false,
    showSubtitle: Boolean = true,
    showTrailingActionSlot: Boolean = true,
    rowMinHeight: Dp = 52.dp,
    horizontalPadding: Dp = 0.dp,
    verticalRowPadding: Dp = 8.dp,
    itemSpacing: Dp = 10.dp,
    showTopDivider: Boolean = false,
    dividerStartIndent: Dp = 0.dp,
    dividerEndIndent: Dp = 0.dp,
    dividerColor: Color = AmTheme.colors.separatorHairline,
    skeletonColor: Color = MochiDefaults.fill(),
) {
    val count = rowCount.coerceAtLeast(1)
    Column(modifier = modifier.fillMaxWidth()) {
        if (showTopDivider) {
            AmHairlineDivider(
                startIndent = horizontalPadding + leadingStartGutter,
                endIndent = dividerEndIndent,
                color = dividerColor,
            )
        }
        repeat(count) { index ->
            val titleFraction = SkeletonTitleWidthFractions[index % SkeletonTitleWidthFractions.size]
            val subtitleFraction = SkeletonSubtitleWidthFractions[index % SkeletonSubtitleWidthFractions.size]
            val resolvedArtworkShape = if (firstRowCircularArtwork && index == 0) CircleShape else artworkShape
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = rowMinHeight)
                    .padding(horizontal = horizontalPadding, vertical = verticalRowPadding),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (leadingStartGutter > 0.dp) {
                    Spacer(modifier = Modifier.width(leadingStartGutter))
                }
                if (showRankSlot) {
                    Box(
                        modifier = Modifier.width(rankSlotWidth),
                        contentAlignment = Alignment.Center,
                    ) {
                        MochiSkeleton(
                            loading = loading,
                            shape = MochiCapsule,
                            color = skeletonColor,
                        ) {
                            Spacer(modifier = Modifier.size(width = 14.dp, height = 13.dp))
                        }
                    }
                    Spacer(modifier = Modifier.width(itemSpacing))
                }
                if (showArtwork) {
                    MochiSkeleton(
                        loading = loading,
                        shape = resolvedArtworkShape,
                        color = skeletonColor,
                    ) {
                        Spacer(modifier = Modifier.size(artworkSize))
                    }
                    Spacer(modifier = Modifier.width(itemSpacing))
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(if (showSubtitle) 6.dp else 0.dp),
                ) {
                    MochiSkeleton(
                        loading = loading,
                        shape = MochiCapsule,
                        color = skeletonColor,
                    ) {
                        Spacer(
                            modifier = Modifier
                                .fillMaxWidth(titleFraction)
                                .height(15.dp),
                        )
                    }
                    if (showSubtitle) {
                        MochiSkeleton(
                            loading = loading,
                            shape = MochiCapsule,
                            color = skeletonColor,
                        ) {
                            Spacer(
                                modifier = Modifier
                                    .fillMaxWidth(subtitleFraction)
                                    .height(12.dp),
                            )
                        }
                    }
                }
                if (showTrailingActionSlot) {
                    Spacer(modifier = Modifier.width(12.dp))
                    MochiSkeleton(
                        loading = loading,
                        shape = MochiCapsule,
                        color = skeletonColor,
                    ) {
                        Spacer(modifier = Modifier.size(width = 20.dp, height = 6.dp))
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                }
            }
            if (index < count - 1) {
                AmHairlineDivider(
                    startIndent = dividerStartIndent,
                    endIndent = dividerEndIndent,
                    color = dividerColor,
                )
            }
        }
    }
}

/**
 * Reusable 2-column album grid skeleton matching `ArtistDetailScreen` album card proportions.
 */
@Composable
fun WeiloMochiAlbumGridSkeleton(
    modifier: Modifier = Modifier,
    loading: Boolean = true,
    rowCount: Int = 3,
    horizontalPadding: Dp = 20.dp,
    columnGap: Dp = 12.dp,
    rowGap: Dp = 20.dp,
    artworkShape: Shape = AmArtworkRadii.GridCardShape,
    skeletonColor: Color = MochiDefaults.fill(),
) {
    val rows = rowCount.coerceAtLeast(1)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding),
        verticalArrangement = Arrangement.spacedBy(rowGap),
    ) {
        repeat(rows) { rowIndex ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(columnGap),
            ) {
                repeat(2) { colIndex ->
                    val cardIndex = rowIndex * 2 + colIndex
                    val titleFraction = SkeletonAlbumTitleWidthFractions[cardIndex % SkeletonAlbumTitleWidthFractions.size]
                    Column(modifier = Modifier.weight(1f)) {
                        MochiSkeleton(
                            loading = loading,
                            shape = artworkShape,
                            color = skeletonColor,
                        ) {
                            Spacer(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f),
                            )
                        }
                        Spacer(modifier = Modifier.height(7.dp))
                        MochiSkeleton(
                            loading = loading,
                            shape = MochiCapsule,
                            color = skeletonColor,
                        ) {
                            Spacer(
                                modifier = Modifier
                                    .fillMaxWidth(titleFraction)
                                    .height(15.dp),
                            )
                        }
                        Spacer(modifier = Modifier.height(5.dp))
                        MochiSkeleton(
                            loading = loading,
                            shape = MochiCapsule,
                            color = skeletonColor,
                        ) {
                            Spacer(
                                modifier = Modifier
                                    .fillMaxWidth(0.32f)
                                    .height(12.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
