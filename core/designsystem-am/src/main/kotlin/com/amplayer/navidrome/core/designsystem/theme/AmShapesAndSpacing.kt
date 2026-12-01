package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle

/**
 * Global G2 continuous curvature (Squircle) shape tokens backed by `Kyant0/Capsule`
 * (`APPLE_MUSIC_UI_SPEC.md` §1.4).
 */
@Immutable
object AmShapes {
    /** 40~48dp list row & MiniPlayer artwork thumbnail. */
    val ArtworkThumb: ContinuousRoundedRectangle = ContinuousRoundedRectangle(6.dp)

    /** 52dp Now Playing Up Next queue compact header artwork. */
    val ArtworkQueue: ContinuousRoundedRectangle = ContinuousRoundedRectangle(8.dp)

    /** 150~180dp grid album / playlist artwork card. */
    val ArtworkCard: ContinuousRoundedRectangle = ContinuousRoundedRectangle(10.dp)

    /** Detail hero & full-screen Now Playing artwork. */
    val ArtworkHero: ContinuousRoundedRectangle = ContinuousRoundedRectangle(12.dp)

    /** Floating MiniPlayer card. */
    val MiniPlayer: ContinuousRoundedRectangle = ContinuousRoundedRectangle(16.dp)

    /** Long-press frosted glass context menu & popovers. */
    val ContextMenu: ContinuousRoundedRectangle = ContinuousRoundedRectangle(18.dp)

    /** Search input field. */
    val SearchField: ContinuousRoundedRectangle = ContinuousRoundedRectangle(10.dp)

    /** Floating tab bar, audio quality capsule, and Play/Shuffle pill buttons. */
    val Pill: ContinuousRoundedRectangle = ContinuousCapsule
}

/**
 * Theme-scoped wrapper exposing [AmShapes] through `AmTheme.shapes`.
 */
@Immutable
data class AmShapeTokens(
    val artworkThumb: ContinuousRoundedRectangle = AmShapes.ArtworkThumb,
    val artworkQueue: ContinuousRoundedRectangle = AmShapes.ArtworkQueue,
    val artworkCard: ContinuousRoundedRectangle = AmShapes.ArtworkCard,
    val artworkHero: ContinuousRoundedRectangle = AmShapes.ArtworkHero,
    val miniPlayer: ContinuousRoundedRectangle = AmShapes.MiniPlayer,
    val contextMenu: ContinuousRoundedRectangle = AmShapes.ContextMenu,
    val searchField: ContinuousRoundedRectangle = AmShapes.SearchField,
    val pill: ContinuousRoundedRectangle = AmShapes.Pill,
)

val DefaultAmShapes: AmShapeTokens = AmShapeTokens()

/**
 * Standard Apple Music layout grid & row height tokens (`APPLE_MUSIC_UI_SPEC.md` §1.4).
 */
@Immutable
data class AmSpacing(
    val xs: Dp = 4.dp,
    val sm: Dp = 8.dp,
    val md: Dp = 12.dp,
    val lg: Dp = 16.dp,
    val xl: Dp = 20.dp,
    val xxl: Dp = 28.dp,
    val screenHorizontal: Dp = 20.dp,
    val playerHorizontal: Dp = 28.dp,
    val tabletPaneGap: Dp = 32.dp,
    val libraryCategoryRowHeight: Dp = 52.dp,
    val albumTrackRowHeight: Dp = 54.dp,
    val artworkTrackRowHeight: Dp = 60.dp,
    val pinnedTopBarHeight: Dp = 44.dp,
    val miniPlayerHeight: Dp = 44.dp,
    val tabBarHeight: Dp = 54.dp,
    val bottomChromeGap: Dp = 7.dp,
)

val DefaultAmSpacing: AmSpacing = AmSpacing()
