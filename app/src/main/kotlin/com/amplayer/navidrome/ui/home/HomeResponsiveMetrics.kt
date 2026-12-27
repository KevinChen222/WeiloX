package com.amplayer.navidrome.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.theme.cachedMochiRoundedRectangle
import com.amplayer.navidrome.ui.common.RootTabLargeTitleMetrics
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Unified pixel-rounded responsive layout metrics for the Home ("主页") screen, derived from the
 * 420-unit reference canvas:
 * - Phone portrait (`W <= 520dp`): proportional `margin = 20/420 * W`, `gap = 12/420 * W`,
 *   `portraitPeek = 127/420 * W`, `squarePeek = 36/420 * W`, `portraitW = W - margin - gap - portraitPeek`
 *   (exact 3:4 aspect ratio `portraitH = portraitW * 4/3`), and
 *   `squareSize = (W - margin - 2*gap - squarePeek) / 2`.
 * - Tablet / landscape (`W > 520dp`): clamps the reference column width so portrait hero cards and
 *   square rails stay balanced instead of scaling linearly to fill wide viewports.
 */
@Immutable
data class HomeResponsiveMetrics(
    val availableWidthDp: Dp,
    val horizontalMargin: Dp,
    val avatarEndPadding: Dp,
    val cardGap: Dp,
    val portraitPeek: Dp,
    val squarePeek: Dp,
    val portraitWidth: Dp,
    val portraitHeight: Dp,
    val squareSize: Dp,
    val isWideViewport: Boolean,
    val portraitCornerRadiusDp: Float = PORTRAIT_CORNER_RADIUS_DP,
    val squareCornerRadiusDp: Float = SQUARE_CORNER_RADIUS_DP,
    val headerRowMinHeight: Dp = HEADER_ROW_MIN_HEIGHT_DP.dp,
    val avatarSize: Dp = AVATAR_SIZE_DP.dp,
    val headerTopOffset: Dp = HEADER_TOP_OFFSET_DP.dp,
    val headerToTopPicksGap: Dp = HEADER_TO_TOP_PICKS_GAP_DP.dp,
    val topPicksHeaderToHeroGap: Dp = TOP_PICKS_HEADER_TO_HERO_GAP_DP.dp,
    val heroBottomToSectionHeaderGap: Dp = HERO_BOTTOM_TO_SECTION_HEADER_GAP_DP.dp,
    val sectionHeaderToCoverGap: Dp = SECTION_HEADER_TO_COVER_GAP_DP.dp,
    val attributedHeaderToCoverGap: Dp = ATTRIBUTED_HEADER_TO_COVER_GAP_DP.dp,
    val coverToTitleGap: Dp = COVER_TO_TITLE_GAP_DP.dp,
    val titleToSubtitleGap: Dp = TITLE_TO_SUBTITLE_GAP_DP.dp,
    val squareRowToNextHeaderGap: Dp = SQUARE_ROW_TO_NEXT_HEADER_GAP_DP.dp,
    val portraitRowToNextHeaderGap: Dp = PORTRAIT_ROW_TO_NEXT_HEADER_GAP_DP.dp,
    val sectionTitleSize: TextUnit = 20.sp,
    val sectionTitleLineHeight: TextUnit = 24.sp,
    val cardTitleSize: TextUnit = 14.sp,
    val cardTitleLineHeight: TextUnit = 16.sp,
    val cardSubtitleSize: TextUnit = 13.sp,
    val cardSubtitleLineHeight: TextUnit = 15.sp,
) {
    val portraitCardShape: Shape
        get() = cachedMochiRoundedRectangle(portraitCornerRadiusDp.dp)

    val squareCardShape: Shape
        get() = cachedMochiRoundedRectangle(squareCornerRadiusDp.dp)

    val portraitAspectRatio: Float
        get() = if (portraitHeight.value > 0f) portraitWidth.value / portraitHeight.value else PORTRAIT_ASPECT_RATIO

    companion object {
        const val REFERENCE_CANVAS_WIDTH_DP: Float = 420f
        const val REFERENCE_MARGIN_DP: Float = 20f
        const val REFERENCE_GAP_DP: Float = 12f
        const val REFERENCE_PORTRAIT_PEEK_DP: Float = 127f
        const val REFERENCE_SQUARE_PEEK_DP: Float = 36f
        const val PORTRAIT_ASPECT_RATIO: Float = 3f / 4f
        const val PORTRAIT_CORNER_RADIUS_DP: Float = 14f
        const val SQUARE_CORNER_RADIUS_DP: Float = 7f
        const val HEADER_ROW_MIN_HEIGHT_DP: Float = RootTabLargeTitleMetrics.ROW_MIN_HEIGHT_DP
        const val AVATAR_SIZE_DP: Float = 30f
        const val AVATAR_REFERENCE_END_PADDING_DP: Float = 24f
        const val WIDE_VIEWPORT_THRESHOLD_DP: Float = 520f
        const val WIDE_COLUMN_WIDTH_CAP_DP: Float = 460f

        const val HEADER_TOP_OFFSET_DP: Float = RootTabLargeTitleMetrics.TOP_OFFSET_DP
        const val HEADER_TO_TOP_PICKS_GAP_DP: Float = 25f
        const val TOP_PICKS_HEADER_TO_HERO_GAP_DP: Float = 14f
        const val HERO_BOTTOM_TO_SECTION_HEADER_GAP_DP: Float = 33f
        const val SECTION_HEADER_TO_COVER_GAP_DP: Float = 13f
        const val ATTRIBUTED_HEADER_TO_COVER_GAP_DP: Float = 15f
        const val COVER_TO_TITLE_GAP_DP: Float = 7f
        const val TITLE_TO_SUBTITLE_GAP_DP: Float = 0f
        const val SQUARE_ROW_TO_NEXT_HEADER_GAP_DP: Float = 33f
        const val PORTRAIT_ROW_TO_NEXT_HEADER_GAP_DP: Float = 33f

        val Reference420: HomeResponsiveMetrics = compute(
            availableWidthDp = REFERENCE_CANVAS_WIDTH_DP,
            density = 3f,
        )

        /**
         * Computes unified pixel-rounded [HomeResponsiveMetrics] for [availableWidthDp] at [density]
         * so all horizontal carousels on the screen share exact left edges and inter-card gaps.
         */
        fun compute(
            availableWidthDp: Float,
            density: Float = 3f,
        ): HomeResponsiveMetrics {
            val safeDensity = if (density.isFinite() && density > 0f) density else 3f
            val safeWidthDp = if (availableWidthDp.isFinite() && availableWidthDp >= 240f) {
                availableWidthDp
            } else {
                REFERENCE_CANVAS_WIDTH_DP
            }
            val isWide = safeWidthDp > WIDE_VIEWPORT_THRESHOLD_DP
            val refWidthDp = if (isWide) min(safeWidthDp, WIDE_COLUMN_WIDTH_CAP_DP) else safeWidthDp
            val refWidthPx = (refWidthDp * safeDensity).roundToInt().coerceAtLeast(1)

            val marginPx = (refWidthPx * (REFERENCE_MARGIN_DP / REFERENCE_CANVAS_WIDTH_DP))
                .roundToInt()
                .coerceAtLeast(1)
            val gapPx = (refWidthPx * (REFERENCE_GAP_DP / REFERENCE_CANVAS_WIDTH_DP))
                .roundToInt()
                .coerceAtLeast(1)
            val portraitPeekPx = (refWidthPx * (REFERENCE_PORTRAIT_PEEK_DP / REFERENCE_CANVAS_WIDTH_DP))
                .roundToInt()
                .coerceAtLeast(1)
            val squarePeekPx = (refWidthPx * (REFERENCE_SQUARE_PEEK_DP / REFERENCE_CANVAS_WIDTH_DP))
                .roundToInt()
                .coerceAtLeast(1)

            val portraitWidthPx = (refWidthPx - marginPx - gapPx - portraitPeekPx).coerceAtLeast(1)
            val portraitHeightPx = (portraitWidthPx * 4f / 3f).roundToInt().coerceAtLeast(1)
            val squareSizePx = ((refWidthPx - marginPx - 2 * gapPx - squarePeekPx) / 2f)
                .roundToInt()
                .coerceAtLeast(1)

            val marginDp = (marginPx / safeDensity).dp
            val avatarEndDp = if (safeWidthDp >= 400f) {
                AVATAR_REFERENCE_END_PADDING_DP.dp
            } else {
                (marginPx / safeDensity + 2f).dp
            }

            return HomeResponsiveMetrics(
                availableWidthDp = safeWidthDp.dp,
                horizontalMargin = marginDp,
                avatarEndPadding = avatarEndDp,
                cardGap = (gapPx / safeDensity).dp,
                portraitPeek = (portraitPeekPx / safeDensity).dp,
                squarePeek = (squarePeekPx / safeDensity).dp,
                portraitWidth = (portraitWidthPx / safeDensity).dp,
                portraitHeight = (portraitHeightPx / safeDensity).dp,
                squareSize = (squareSizePx / safeDensity).dp,
                isWideViewport = isWide,
            )
        }
    }
}

@Composable
internal fun rememberHomeResponsiveMetrics(availableWidth: Dp): HomeResponsiveMetrics {
    val density = LocalDensity.current.density
    return remember(availableWidth, density) {
        HomeResponsiveMetrics.compute(
            availableWidthDp = availableWidth.value,
            density = density,
        )
    }
}

/**
 * Lightweight volatile snapshot bridging Home's active hero and section counts into
 * `/v1/state` automation extras without adding Compose state reads.
 */
internal object HomeAutomationSnapshotStore {
    @Volatile
    var heroCount: Int = 0

    @Volatile
    var sectionCount: Int = 0

    fun update(heroCount: Int, sectionCount: Int) {
        this.heroCount = heroCount.coerceAtLeast(0)
        this.sectionCount = sectionCount.coerceAtLeast(0)
    }

    fun clearForTesting() {
        heroCount = 0
        sectionCount = 0
    }
}
