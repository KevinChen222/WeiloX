package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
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
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.LocalAnchorCardRegistry
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.LocalLibraryTitleZoomRegistry
import com.amplayer.navidrome.ui.navigation.albumZoomSourceTopChrome
import com.amplayer.navidrome.ui.navigation.libraryTitleZoomTargetTitle
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.list.MochiIndexBar
import ui.feice.mochi.list.MochiIndexBarDefaults

internal val LocalLibrarySubPageIsRootTab = compositionLocalOf { false }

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
    val bottomClearance = LocalAmBottomChromePadding.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val albumZoomController = LocalAlbumZoomController.current
    val anchorRegistry = LocalAnchorCardRegistry.current
    val titleZoomRegistry = LocalLibraryTitleZoomRegistry.current
    val isOccludedByAlbumZoom = albumZoomController != null &&
        albumZoomController.isActive &&
        albumZoomController.phase == JellyZoomPhase.SETTLED
    val topBarBackdrop = rememberLiquidBackdrop()
    val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
    val cornerGlassSpec = remember(colors.isDark) {
        resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
    }
    val topBarBackdropEnabled = !isOccludedByAlbumZoom && browseBackdropAllowed()

    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val topChromeClearance = statusBarTop + AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight
    val contentPadding = PaddingValues(
        start = 20.dp,
        end = if (showAzBar) MochiIndexBarDefaults.Width + 6.dp else 20.dp,
        top = topChromeClearance + 10.dp,
        bottom = bottomClearance + 16.dp,
    )

    val subPageTopChromeKey = remember { AlbumZoomTopChromeKey() }
    val needsTopChromePatch = albumZoomController?.isActive == true ||
        anchorRegistry?.activeTopChromeKey == subPageTopChromeKey

    CompositionLocalProvider(LocalAlbumZoomTopChromeKey provides subPageTopChromeKey) {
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
                            isNavTransitioning &&
                                anchorRegistry?.activeTopChromeKey != subPageTopChromeKey &&
                                anchorRegistry?.isActiveFlightClosing != true &&
                                titleZoomRegistry?.isActiveFlightClosing != true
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
                            top = AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight,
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
                    backdrop = topBarBackdrop,
                    enableProgressiveBlur = topBarBackdropEnabled,
                )

                DetailCornerTopBar(
                    modifier = Modifier.align(Alignment.TopCenter),
                ) {
                    if (!LocalLibrarySubPageIsRootTab.current) {
                        DetailCornerBackButton(
                            onClick = onBack,
                            spec = cornerGlassSpec,
                            iconTint = colors.labelPrimary,
                            backdrop = topBarBackdrop,
                            canSampleBackdrop = { topBarBackdropEnabled },
                            testTag = "library_subpage_back",
                            modifier = Modifier.align(Alignment.CenterStart),
                        )
                    }
                    Text(
                        text = pageTitle,
                        style = AmTheme.typography.navInlineTitle,
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .libraryTitleZoomTargetTitle(
                                label = pageTitle,
                                textStyle = AmTheme.typography.navInlineTitle,
                                textColor = colors.labelPrimary,
                                isInline = true,
                            )
                            .graphicsLayer {
                                alpha = (1f - collapseState.largeTitleAlpha()).coerceIn(0f, 1f)
                            },
                    )
                    trailingTopBarAction?.invoke(
                        this,
                        topBarBackdrop,
                        { topBarBackdropEnabled },
                    )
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
    val textStyle = AmTheme.typography.largeTitle
    val textColor = AmTheme.colors.labelPrimary
    Text(
        text = title,
        style = textStyle,
        color = textColor,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .padding(bottom = bottomPadding)
            .libraryTitleZoomTargetTitle(
                label = title,
                textStyle = textStyle,
                textColor = textColor,
                isInline = false,
                alphaProvider = collapseState.largeTitleAlpha,
            )
            .graphicsLayer {
                alpha = collapseState.largeTitleAlpha().coerceIn(0f, 1f)
            },
    )
}
