package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import ui.feice.mochi.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.ui.common.RootTabLargeTitleMetrics
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.LocalAnchorCardRegistry
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandRegistry
import com.amplayer.navidrome.ui.navigation.MochiCardExpandSharedSlot
import com.amplayer.navidrome.ui.navigation.albumZoomSourceTopChrome
import com.amplayer.navidrome.ui.navigation.mochiCardExpandSharedTarget
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.effect.content.mochiBlurReveal
import ui.feice.mochi.list.MochiIndexBar
import ui.feice.mochi.list.MochiIndexBarDefaults

internal val LocalLibrarySubPageIsRootTab = compositionLocalOf { false }
internal val LocalLibraryRootTabTrailingClearanceDp = compositionLocalOf { 0.dp }

internal object LibrarySubPageMetrics {
    val HorizontalPadding: Dp = 20.dp
    val PushedSubPageTopExtraGap: Dp = 10.dp
    val RootTabTitleTrailingGap: Dp = 12.dp
    val BottomClearanceExtra: Dp = 16.dp
    val AzBarEndExtraGap: Dp = 6.dp
    const val TopScrimVisibilityThreshold: Float = 0.005f
}

/**
 * Computes top content padding for Library subpages:
 * - Root bottom-bar tabs ([isRootTab] = true) begin their `44.dp` large-title band directly at
 *   `statusBarTop + RootTabLargeTitleMetrics.TopOffset` (`+14.dp`), matching Home's top chrome
 *   header pixel-for-pixel.
 * - Pushed subpages ([isRootTab] = false) sit below the floating `44.dp` back-button row plus
 *   `10.dp` gap (`statusBarTop + 60.dp`).
 */
internal fun computeLibrarySubPageTopContentPadding(
    statusBarTop: Dp,
    isRootTab: Boolean,
): Dp = if (isRootTab) {
    RootTabLargeTitleMetrics.topContentPadding(statusBarTop)
} else {
    statusBarTop +
        AmTopChromeMetrics.TopOffset +
        AmTopChromeMetrics.ControlRowHeight +
        LibrarySubPageMetrics.PushedSubPageTopExtraGap
}

/**
 * Computes the extra end padding a root-tab [LibrarySubPageLargeTitle] needs inside its scroll
 * container so the title keeps [trailingGap] (`12.dp`, matching `AmLargeTitleHeader`) clear of a
 * floating top-right control of width [trailingActionWidth] in [DetailCornerTopBar].
 */
internal fun computeLibraryRootTabTitleEndPadding(
    isRootTab: Boolean,
    trailingActionWidth: Dp,
    contentPaddingEnd: Dp = LibrarySubPageMetrics.HorizontalPadding,
    topBarEndPadding: Dp = DetailCornerChromeMetrics.HorizontalPadding,
    trailingGap: Dp = LibrarySubPageMetrics.RootTabTitleTrailingGap,
): Dp {
    if (!isRootTab || trailingActionWidth <= 0.dp) return 0.dp
    val neededFromScreenEnd = topBarEndPadding + trailingActionWidth + trailingGap
    return (neededFromScreenEnd - contentPaddingEnd).coerceAtLeast(0.dp)
}

/**
 * Computes the vertical offset (below status bar) of the large-title text box itself.
 * On root tabs, the title is vertically centered inside `max(44.dp, titleTextHeight)` starting at
 * `RootTabLargeTitleMetrics.TopOffset`, identical to Home's large title header.
 */
internal fun computeLibrarySubPageLargeTitleTopOffsetBelowStatusBar(
    isRootTab: Boolean,
    titleTextHeight: Dp = RootTabLargeTitleMetrics.DefaultTitleLineHeight,
): Dp = if (isRootTab) {
    RootTabLargeTitleMetrics.titleTopOffsetBelowStatusBar(titleTextHeight)
} else {
    AmTopChromeMetrics.TopOffset +
        AmTopChromeMetrics.ControlRowHeight +
        LibrarySubPageMetrics.PushedSubPageTopExtraGap
}

/**
 * Determines whether top-chrome offscreen backdrop recording should stay active.
 * On root tabs without a floating trailing control, recording sleeps at scroll=0 until the top
 * progressive scrim activates, matching `ListenNowScreen` and `LibraryRootScreen`.
 */
internal fun shouldSuppressLibrarySubPageTopBarBackdropForAlbumZoom(
    isActive: Boolean,
    phase: JellyZoomPhase,
    hasActiveSourceScrolled: Boolean,
    isOffscreenDissolving: Boolean,
): Boolean = isActive && (
    phase == JellyZoomPhase.SETTLED ||
        (phase == JellyZoomPhase.CLOSING && !hasActiveSourceScrolled && !isOffscreenDissolving)
    )

internal fun shouldEnableLibrarySubPageTopBarBackdrop(
    isRootTab: Boolean,
    hasTrailingAction: Boolean,
    isPinned: Boolean,
    isScrimVisible: Boolean,
    isOccludedByAlbumZoom: Boolean,
    browseBackdropAllowed: Boolean,
): Boolean {
    if (isOccludedByAlbumZoom || !browseBackdropAllowed) return false
    if (!isRootTab) return true
    return hasTrailingAction || isPinned || isScrimVisible
}

internal val LibraryAzLetters: List<Char> = ('A'..'Z').toList() + '#'
internal val LibraryAzLabels: ImmutableList<String> = LibraryAzLetters.map { it.toString() }.toImmutableList()

internal fun indexLetterFor(raw: String): Char {
    val ch = raw.trim().firstOrNull()?.uppercaseChar() ?: return '#'
    return if (ch in 'A'..'Z') ch else '#'
}

internal fun buildLetterIndexMap(names: List<String>, headerOffset: Int): Map<Char, Int> {
    val result = mutableMapOf<Char, Int>()
    names.forEachIndexed { index, name ->
        val letter = indexLetterFor(name)
        if (letter !in result) {
            result[letter] = headerOffset + index
        }
    }
    return result
}

internal fun resolveClosestIndex(map: Map<Char, Int>, letter: Char): Int? {
    map[letter]?.let { return it }
    val pos = LibraryAzLetters.indexOf(letter).coerceAtLeast(0)
    for (i in pos until LibraryAzLetters.size) {
        map[LibraryAzLetters[i]]?.let { return it }
    }
    for (i in pos downTo 0) {
        map[LibraryAzLetters[i]]?.let { return it }
    }
    return null
}

/**
 * Shared scaffold for all Library subpages (Albums, Genre Albums, Artists, Playlists, Genres,
 * Starred, Music Folders): owns the Liquid Glass top chrome, AlbumZoom top-chrome patching,
 * optional right-edge A-Z [MochiIndexBar], and uniform top/bottom content clearance.
 */
@Composable
internal fun LibrarySubPageScaffold(
    pageTitle: String,
    testTag: String,
    collapseState: AmLargeTitleCollapseState,
    onBack: () -> Unit,
    handleSystemBack: Boolean = true,
    showAzBar: Boolean = false,
    onSelectAzLetter: ((Char) -> Unit)? = null,
    trailingTopBarAction: (@Composable BoxScope.(topBarBackdrop: LiquidBackdrop, canSampleBackdrop: () -> Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: @Composable (contentPadding: PaddingValues) -> Unit,
) {
    if (handleSystemBack) {
        BackHandler(onBack = onBack)
    }

    val colors = AmTheme.colors
    val density = LocalDensity.current
    val isRootTab = LocalLibrarySubPageIsRootTab.current
    val hasTrailingAction = trailingTopBarAction != null
    val bottomClearance = LocalAmBottomChromePadding.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val albumZoomController = LocalAlbumZoomController.current
    val anchorRegistry = LocalAnchorCardRegistry.current
    val mochiCardRegistry = LocalMochiCardExpandRegistry.current
    val isOccludedByAlbumZoom by remember(albumZoomController) {
        derivedStateOf {
            albumZoomController != null && shouldSuppressLibrarySubPageTopBarBackdropForAlbumZoom(
                isActive = albumZoomController.isActive,
                phase = albumZoomController.phase,
                hasActiveSourceScrolled = albumZoomController.hasActiveSourceScrolled(),
                isOffscreenDissolving = albumZoomController.isOffscreenDissolving,
            )
        }
    }
    val topBarBackdrop = rememberLiquidBackdrop()
    val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
    val cornerGlassSpec = remember(colors.isDark) {
        resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
    }
    val topBarScrimAlphaState = animateFloatAsState(
        targetValue = if (isRootTab && !collapseState.isPinned) 0f else 1f,
        animationSpec = AmMotion.SoftFadeSpring,
        label = "library_subpage_top_scrim_alpha",
    )
    val isTopBarScrimVisible by remember(topBarScrimAlphaState) {
        derivedStateOf {
            topBarScrimAlphaState.value > LibrarySubPageMetrics.TopScrimVisibilityThreshold
        }
    }
    val topBarBackdropEnabled = shouldEnableLibrarySubPageTopBarBackdrop(
        isRootTab = isRootTab,
        hasTrailingAction = hasTrailingAction,
        isPinned = collapseState.isPinned,
        isScrimVisible = isTopBarScrimVisible,
        isOccludedByAlbumZoom = isOccludedByAlbumZoom,
        browseBackdropAllowed = browseBackdropAllowed(),
    )

    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val topBarTopOffset = RootTabLargeTitleMetrics.topOffsetFor(isRootTab)
    val topChromeClearance = statusBarTop + topBarTopOffset + AmTopChromeMetrics.ControlRowHeight
    val contentEndPadding = if (showAzBar) {
        MochiIndexBarDefaults.Width + LibrarySubPageMetrics.AzBarEndExtraGap
    } else {
        LibrarySubPageMetrics.HorizontalPadding
    }
    val contentPadding = PaddingValues(
        start = LibrarySubPageMetrics.HorizontalPadding,
        end = contentEndPadding,
        top = computeLibrarySubPageTopContentPadding(
            statusBarTop = statusBarTop,
            isRootTab = isRootTab,
        ),
        bottom = bottomClearance + LibrarySubPageMetrics.BottomClearanceExtra,
    )
    var trailingActionWidthPx by remember(isRootTab, hasTrailingAction) {
        mutableIntStateOf(
            if (isRootTab && hasTrailingAction) {
                with(density) { DetailCornerChromeMetrics.ControlHeight.roundToPx() }
            } else {
                0
            },
        )
    }
    val rootTabTitleTrailingClearance = computeLibraryRootTabTitleEndPadding(
        isRootTab = isRootTab,
        trailingActionWidth = if (isRootTab && hasTrailingAction) {
            with(density) { trailingActionWidthPx.toDp() }
        } else {
            0.dp
        },
        contentPaddingEnd = contentEndPadding,
    )

    val subPageTopChromeKey = remember { AlbumZoomTopChromeKey() }
    val needsTopChromePatch = albumZoomController?.isActive == true ||
        anchorRegistry?.activeTopChromeKey == subPageTopChromeKey

    CompositionLocalProvider(
        LocalAlbumZoomTopChromeKey provides subPageTopChromeKey,
        LocalLibraryRootTabTrailingClearanceDp provides rootTabTitleTrailingClearance,
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .testTag(testTag)
                .background(colors.bgCanvas),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .liquidGlassSource(
                        backdrop = topBarBackdrop,
                        enabled = topBarBackdropEnabled,
                        freezeRecording = {
                            albumZoomController?.shouldFreezeSourceTopChromeBackdrop(subPageTopChromeKey) == true ||
                                (
                                    isNavTransitioning &&
                                        anchorRegistry?.activeTopChromeKey != subPageTopChromeKey &&
                                        anchorRegistry?.isActiveFlightClosing != true &&
                                        mochiCardRegistry?.activeTopChromeKey != subPageTopChromeKey &&
                                        mochiCardRegistry?.isActiveFlightClosing != true
                                    )
                        },
                        onDrawOverlay = if (needsTopChromePatch) {
                            { backdropOriginInRoot ->
                                albumZoomController?.drawPatchedSourceArtworkInBackdrop(
                                    key = subPageTopChromeKey,
                                    backdropOriginInRoot = backdropOriginInRoot,
                                    drawScope = this,
                                )
                                anchorRegistry?.drawPatchedAnchorCardInBackdrop(
                                    key = subPageTopChromeKey,
                                    backdropOriginInRoot = backdropOriginInRoot,
                                    drawScope = this,
                                )
                            }
                        } else {
                            null
                        },
                        maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                    )
                    .background(colors.bgCanvas),
            ) {
                content(contentPadding)
            }

            if (showAzBar && onSelectAzLetter != null) {
                val dockBackdropScrollSignal = LocalAmDockBackdropScrollSignal.current
                MochiIndexBar(
                    labels = LibraryAzLabels,
                    onSelect = { index ->
                        val letter = LibraryAzLetters.getOrNull(index) ?: return@MochiIndexBar
                        onSelectAzLetter(letter)
                        dockBackdropScrollSignal?.requestSettledSample()
                    },
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .statusBarsPadding()
                        .padding(
                            top = topBarTopOffset + AmTopChromeMetrics.ControlRowHeight,
                            bottom = bottomClearance,
                        )
                        .testTag("az_index_bar"),
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .albumZoomSourceTopChrome(subPageTopChromeKey),
            ) {
                AmTopProgressiveScrim(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(topChromeClearance + AmTopChromeMetrics.ProgressiveScrimOverhang),
                    baseColor = colors.bgCanvas,
                    alphaProvider = if (isRootTab) {
                        { topBarScrimAlphaState.value }
                    } else {
                        { 1f }
                    },
                    backdrop = topBarBackdrop,
                    enableProgressiveBlur = topBarBackdropEnabled,
                    canSampleBackdrop = { topBarBackdropEnabled },
                )

                if (!isRootTab || hasTrailingAction) {
                    DetailCornerTopBar(
                        modifier = Modifier.align(Alignment.TopCenter),
                        topOffset = topBarTopOffset,
                    ) {
                        if (!isRootTab) {
                            DetailCornerBackButton(
                                onClick = onBack,
                                spec = cornerGlassSpec,
                                iconTint = colors.labelPrimary,
                                backdrop = topBarBackdrop,
                                canSampleBackdrop = { topBarBackdropEnabled },
                                testTag = "library_subpage_back",
                                modifier = Modifier.align(Alignment.CenterStart),
                            )
                            Text(
                                text = pageTitle,
                                style = AmTheme.typography.navInlineTitle,
                                color = colors.labelPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .mochiCardExpandSharedTarget(
                                        slot = MochiCardExpandSharedSlot.TITLE,
                                        isInlineTopBarTitle = true,
                                    )
                                    .graphicsLayer {
                                        alpha = (1f - collapseState.largeTitleAlpha()).coerceIn(0f, 1f)
                                    },
                            )
                        }
                        if (trailingTopBarAction != null) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .onSizeChanged { size ->
                                        if (isRootTab && size.width != trailingActionWidthPx) {
                                            trailingActionWidthPx = size.width
                                        }
                                    },
                            ) {
                                trailingTopBarAction.invoke(
                                    this,
                                    topBarBackdrop,
                                    { topBarBackdropEnabled },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LibrarySubPageLargeTitle(
    title: String,
    collapseState: AmLargeTitleCollapseState,
    bottomPadding: Dp = 0.dp,
) {
    val typography = AmTheme.typography
    val textColor = AmTheme.colors.labelPrimary
    val isRootTab = LocalLibrarySubPageIsRootTab.current
    if (isRootTab) {
        val rootTitleStyle = remember(typography) { RootTabLargeTitleMetrics.resolveTitleStyle(typography) }
        val trailingEndClearance = LocalLibraryRootTabTrailingClearanceDp.current
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = trailingEndClearance, bottom = bottomPadding)
                .defaultMinSize(minHeight = RootTabLargeTitleMetrics.RowMinHeight),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = title,
                style = rootTitleStyle,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                minFontScale = 0.85f,
                modifier = Modifier.mochiBlurReveal(
                    visible = collapseState.largeTitleAlpha,
                    blur = 3.dp,
                    rise = 4.dp,
                ),
            )
        }
    } else {
        Text(
            text = title,
            style = typography.largeTitle,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(bottom = bottomPadding)
                .mochiCardExpandSharedTarget(
                    slot = MochiCardExpandSharedSlot.TITLE,
                    isInlineTopBarTitle = false,
                    alphaProvider = collapseState.largeTitleAlpha,
                )
                .graphicsLayer {
                    alpha = collapseState.largeTitleAlpha().coerceIn(0f, 1f)
                },
        )
    }
}
