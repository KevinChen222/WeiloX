package com.amplayer.navidrome.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AmTypography
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.effect.content.mochiBlurReveal

/**
 * Single source of truth for root bottom-bar tab large-title geometry and typography, derived
 * directly from Home's top chrome header so switching across Home, Library, Search, and any
 * user-pinned custom bottom-bar tab preserves exact vertical Y height and control centerline
 * alignment with zero jump.
 */
@Immutable
internal object RootTabLargeTitleMetrics {
    const val TOP_OFFSET_DP: Float = 14f
    const val ROW_MIN_HEIGHT_DP: Float = 44f
    const val TITLE_FONT_SIZE_SP: Float = 34f
    const val TITLE_LINE_HEIGHT_SP: Float = 40f

    val TopOffset: Dp = TOP_OFFSET_DP.dp
    val RowMinHeight: Dp = ROW_MIN_HEIGHT_DP.dp
    val DefaultTitleLineHeight: Dp = TITLE_LINE_HEIGHT_SP.dp
    val TitleFontSize: TextUnit = TITLE_FONT_SIZE_SP.sp
    val TitleLineHeight: TextUnit = TITLE_LINE_HEIGHT_SP.sp
    val TitleFontWeight: FontWeight = FontWeight.ExtraBold
    val DefaultBottomPadding: Dp = 10.dp
    val TrailingContentGap: Dp = 12.dp

    fun resolveTitleStyle(typography: AmTypography): TextStyle = typography.largeTitle.copy(
        fontSize = TitleFontSize,
        lineHeight = TitleLineHeight,
        fontWeight = TitleFontWeight,
    )

    fun topOffsetFor(isRootTab: Boolean): Dp =
        if (isRootTab) TopOffset else AmTopChromeMetrics.TopOffset

    fun topContentPadding(statusBarTop: Dp): Dp = statusBarTop + TopOffset

    fun titleTopOffsetBelowStatusBar(titleTextHeight: Dp = DefaultTitleLineHeight): Dp {
        val rowHeight = maxOf(RowMinHeight, titleTextHeight)
        return TopOffset + (rowHeight - titleTextHeight) / 2f
    }

    fun titleCenterYBelowStatusBar(titleTextHeight: Dp = DefaultTitleLineHeight): Dp {
        val rowHeight = maxOf(RowMinHeight, titleTextHeight)
        return TopOffset + rowHeight / 2f
    }

    fun controlCenterYBelowStatusBar(controlHeight: Dp = RowMinHeight): Dp {
        val rowHeight = maxOf(RowMinHeight, controlHeight)
        return TopOffset + rowHeight / 2f
    }
}

/**
 * Root-tab large title header matching Home's exact vertical offset (`14.dp` below status bar),
 * `44.dp` control row height, and `34sp / 40sp ExtraBold` typography, with zero-recomposition
 * scroll fade-out and vertically centered trailing actions.
 */
@Composable
internal fun RootTabLargeTitleHeader(
    title: String,
    collapseState: AmLargeTitleCollapseState,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    includeTopBarSpacer: Boolean = true,
    bottomPadding: Dp = RootTabLargeTitleMetrics.DefaultBottomPadding,
    trailingContent: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = AmTheme.colors
    val spacing = AmTheme.spacing
    val typography = AmTheme.typography
    val titleStyle = remember(typography) { RootTabLargeTitleMetrics.resolveTitleStyle(typography) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (includeTopBarSpacer) {
                    Modifier.statusBarsPadding()
                } else {
                    Modifier
                },
            )
            .padding(horizontal = spacing.screenHorizontal)
            .padding(top = RootTabLargeTitleMetrics.TopOffset, bottom = bottomPadding),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = RootTabLargeTitleMetrics.RowMinHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .mochiBlurReveal(
                        visible = collapseState.largeTitleAlpha,
                        blur = 3.dp,
                        rise = 4.dp,
                    ),
            ) {
                MochiText(
                    text = title,
                    style = titleStyle,
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    minFontScale = 0.85f,
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    BasicText(
                        text = subtitle,
                        style = typography.subhead.copy(color = colors.labelSecondary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailingContent != null) {
                Spacer(modifier = Modifier.width(RootTabLargeTitleMetrics.TrailingContentGap))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    content = trailingContent,
                )
            }
        }
    }
}
