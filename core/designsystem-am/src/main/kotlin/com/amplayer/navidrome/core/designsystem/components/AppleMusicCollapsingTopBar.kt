package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.motion.AmSheetReboundPhysics
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.components.liquidGlassSurface
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * Scroll-driven state for Apple Music's dual-layer zero-reflow Large Title (`34sp Bold`)
 * to Pinned Inline Title (`17sp SemiBold`) collapsing navigation bar (`APPLE_MUSIC_UI_SPEC.md` §1.3).
 *
 * Continuous scroll progress and pull-down overscroll are read strictly through lambdas inside
 * `Modifier.graphicsLayer`, guaranteeing zero layout reflow and zero recompositions while scrolling.
 */
@Stable
class AmLargeTitleCollapseState internal constructor(
    private val isAtTopProvider: () -> Boolean,
    private val currentScrollYPxProvider: () -> Float,
    private val collapseStartPx: Float,
    private val collapseEndPx: Float,
    private val pinThresholdPx: Float,
    private val scope: CoroutineScope,
) {
    private val pullOverscrollAnim = Animatable(0f)

    /**
     * Threshold-derived boolean that flips only once when scrolling across [pinThresholdPx]
     * (`38.dp` by default), triggering the pinned bar's crisp spring fade-in.
     */
    val isPinned: Boolean by derivedStateOf {
        currentScrollYPxProvider() > pinThresholdPx
    }

    /**
     * Lambda returning `[0f, 1f]` alpha for [AmLargeTitleHeader] across `28.dp .. 46.dp`.
     * Read inside `Modifier.graphicsLayer` to avoid recomposing the header during scroll.
     */
    val largeTitleAlpha: () -> Float = {
        val scrollY = currentScrollYPxProvider()
        when {
            scrollY <= collapseStartPx -> 1f
            scrollY >= collapseEndPx -> 0f
            else -> 1f - ((scrollY - collapseStartPx) / (collapseEndPx - collapseStartPx).coerceAtLeast(1f))
        }
    }

    /**
     * Lambda returning current pull-to-stretch overscroll in pixels (positive during downward pull,
     * briefly negative during spring release compression micro-bounce).
     */
    val pullOverscrollPx: () -> Float = { pullOverscrollAnim.value }

    /**
     * Attach via `Modifier.nestedScroll(collapseState.overscrollConnection)` on the parent container
     * of the scrollable list or grid to enable Q-elastic pull-down stretch and spring rebound.
     */
    val overscrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source == NestedScrollSource.UserInput) {
                if (available.y < 0f && pullOverscrollAnim.value > 0f) {
                    val next = (pullOverscrollAnim.value + available.y).coerceAtLeast(0f)
                    val consumed = next - pullOverscrollAnim.value
                    scope.launch(start = CoroutineStart.UNDISPATCHED) { pullOverscrollAnim.snapTo(next) }
                    return Offset(0f, consumed)
                } else if (pullOverscrollAnim.value < 0f && available.y != 0f) {
                    scope.launch(start = CoroutineStart.UNDISPATCHED) { pullOverscrollAnim.snapTo(0f) }
                }
            }
            return Offset.Zero
        }

        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset {
            if (source == NestedScrollSource.UserInput && available.y > 0f && isAtTopProvider()) {
                val dampedDelta = available.y * 0.64f
                val base = pullOverscrollAnim.value.coerceAtLeast(0f)
                val next = (base + dampedDelta).coerceAtMost(440f)
                scope.launch(start = CoroutineStart.UNDISPATCHED) { pullOverscrollAnim.snapTo(next) }
                return Offset(0f, available.y)
            }
            return Offset.Zero
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (abs(pullOverscrollAnim.value) > 0.1f) {
                scope.launch {
                    pullOverscrollAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = AmSheetReboundPhysics.overscrollReboundSpring(),
                    )
                }
                return if (available.y > 0f) available else Velocity.Zero
            }
            return Velocity.Zero
        }
    }
}

@Composable
fun rememberLargeTitleCollapseState(
    listState: LazyListState,
    collapseStartDp: Dp = 28.dp,
    collapseEndDp: Dp = 46.dp,
    pinThresholdDp: Dp = 38.dp,
): AmLargeTitleCollapseState {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val startPx = with(density) { collapseStartDp.toPx() }
    val endPx = with(density) { collapseEndDp.toPx() }
    val pinPx = with(density) { pinThresholdDp.toPx() }
    return remember(listState, startPx, endPx, pinPx, scope) {
        AmLargeTitleCollapseState(
            isAtTopProvider = {
                listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
            },
            currentScrollYPxProvider = {
                if (listState.firstVisibleItemIndex == 0) {
                    listState.firstVisibleItemScrollOffset.toFloat()
                } else {
                    endPx + pinPx + 1f
                }
            },
            collapseStartPx = startPx,
            collapseEndPx = endPx,
            pinThresholdPx = pinPx,
            scope = scope,
        )
    }
}

@Composable
fun rememberLargeTitleCollapseState(
    gridState: LazyGridState,
    collapseStartDp: Dp = 28.dp,
    collapseEndDp: Dp = 46.dp,
    pinThresholdDp: Dp = 38.dp,
): AmLargeTitleCollapseState {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val startPx = with(density) { collapseStartDp.toPx() }
    val endPx = with(density) { collapseEndDp.toPx() }
    val pinPx = with(density) { pinThresholdDp.toPx() }
    return remember(gridState, startPx, endPx, pinPx, scope) {
        AmLargeTitleCollapseState(
            isAtTopProvider = {
                gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset == 0
            },
            currentScrollYPxProvider = {
                if (gridState.firstVisibleItemIndex == 0) {
                    gridState.firstVisibleItemScrollOffset.toFloat()
                } else {
                    endPx + pinPx + 1f
                }
            },
            collapseStartPx = startPx,
            collapseEndPx = endPx,
            pinThresholdPx = pinPx,
            scope = scope,
        )
    }
}

/**
 * First-item `LazyColumn` header rendering Apple Music's `34sp Bold` Large Title with
 * bottom-left anchored (`TransformOrigin(0f, 1f)`) rubber-band overscroll magnification and
 * zero-recomposition scroll fade out.
 */
@Composable
fun AmLargeTitleHeader(
    title: String,
    modifier: Modifier = Modifier,
    titleAlpha: () -> Float = { 1f },
    overscrollPx: () -> Float = { 0f },
    subtitle: String? = null,
    includeTopBarSpacer: Boolean = true,
    trailingContent: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = AmTheme.colors
    val spacing = AmTheme.spacing

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (includeTopBarSpacer) {
                    Modifier
                        .statusBarsPadding()
                        .padding(top = spacing.pinnedTopBarHeight)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = spacing.screenHorizontal)
            .padding(top = 6.dp, bottom = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .graphicsLayer {
                        alpha = titleAlpha().coerceIn(0f, 1f)
                    },
            ) {
                BasicText(
                    text = title,
                    style = AmTheme.typography.largeTitle.copy(color = colors.labelPrimary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    BasicText(
                        text = subtitle,
                        style = AmTheme.typography.subhead.copy(color = colors.labelSecondary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (trailingContent != null) {
                Spacer(modifier = Modifier.width(12.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    content = trailingContent,
                )
            }
        }
    }
}

/**
 * Convenience overload accepting [AmLargeTitleCollapseState] directly.
 */
@Composable
fun AmLargeTitleHeader(
    title: String,
    collapseState: AmLargeTitleCollapseState,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    includeTopBarSpacer: Boolean = true,
    trailingContent: (@Composable RowScope.() -> Unit)? = null,
) {
    AmLargeTitleHeader(
        title = title,
        modifier = modifier,
        titleAlpha = collapseState.largeTitleAlpha,
        overscrollPx = collapseState.pullOverscrollPx,
        subtitle = subtitle,
        includeTopBarSpacer = includeTopBarSpacer,
        trailingContent = trailingContent,
    )
}

/**
 * Fixed pinned top navigation bar (`statusBarsPadding` + `44.dp`) whose centered `17sp SemiBold`
 * inline title, frosted glass backdrop, and bottom `0.5dp` hairline divider spring-fade in cleanly
 * once [visible] becomes true (`APPLE_MUSIC_UI_SPEC.md` §1.3).
 */
@Composable
fun AmPinnedGlassTopBar(
    title: String,
    visible: Boolean,
    modifier: Modifier = Modifier,
    onBackClick: (() -> Unit)? = null,
    backLabel: String = "返回",
    blurEnabled: Boolean = true,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = AmTheme.colors
    val spacing = AmTheme.spacing
    val barAlpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = AmMotion.SoftFadeSpring,
        label = "am_pinned_top_bar_alpha",
    )

    Box(
        modifier = modifier.fillMaxWidth(),
    ) {
        // Frosted glass backdrop + 0.5dp bottom hairline only mounted/drawn when barAlpha > 0
        if (barAlpha > 0.005f) {
            val topBarFrostedBrush = remember(colors.glassFallbackBar, colors.glassTintBar) {
                Brush.verticalGradient(
                    colors = listOf(
                        colors.glassFallbackBar.copy(alpha = 0.94f),
                        colors.glassTintBar.copy(alpha = 0.88f),
                    ),
                )
            }
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = barAlpha }
                    .liquidGlassSurface(
                        shape = RectangleShape,
                        blurRadius = 22.dp,
                        tintColor = colors.glassTintBar,
                        borderColor = colors.separatorHairline,
                        blurEnabled = blurEnabled,
                        showBorder = false,
                        // Pinned top bar lives inside the browsing LiquidBackdrop source tree and
                        // uses RectangleShape, so render translucent veil cleanly without self-sampling.
                        backdrop = null,
                    )
                    .background(brush = topBarFrostedBrush),
            )
            AmHairlineDivider(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .graphicsLayer { alpha = barAlpha },
            )
        }

        // Foreground 44dp navigation row
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(spacing.pinnedTopBarHeight)
                .padding(horizontal = 12.dp),
        ) {
            if (onBackClick != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = onBackClick,
                        )
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(
                        painter = rememberVectorPainter(AmIcons.ChevronLeft),
                        contentDescription = backLabel,
                        colorFilter = ColorFilter.tint(colors.brandPrimary),
                        modifier = Modifier.size(20.dp),
                    )
                    if (backLabel.isNotEmpty()) {
                        BasicText(
                            text = backLabel,
                            style = AmTheme.typography.headline.copy(color = colors.brandPrimary),
                            maxLines = 1,
                        )
                    }
                }
            }

            BasicText(
                text = title,
                style = AmTheme.typography.navInlineTitle.copy(
                    color = colors.labelPrimary,
                    textAlign = TextAlign.Center,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth(0.56f)
                    .graphicsLayer { alpha = barAlpha },
            )

            if (actions != null) {
                Row(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    content = actions,
                )
            }
        }
    }
}
