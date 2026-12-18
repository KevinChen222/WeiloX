package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import ui.feice.mochi.shape.MochiCapsule
import ui.feice.mochi.shape.MochiConcentric
import ui.feice.mochi.shape.MochiConcentricContainer
import ui.feice.mochi.shape.MochiContinuity
import ui.feice.mochi.shape.MochiRoundedRectangle

/**
 * Single source of truth for album / artwork corner radii across WeiloX.
 *
 * Visual clip shapes and `AlbumZoomTransition` anchor metadata (`toAnchor(cornerRadiusDp = ...)`)
 * MUST read from the same constant here so shared-artwork handoffs remain corner-continuous with
 * zero jump frames. All shapes are backed by `MochiContinuity` G2 continuous curvature
 * (`MochiRoundedRectangle`).
 */
@Immutable
object AmArtworkRadii {
    /** Listen Now Hero editorial album card corner radius (dp). */
    const val HeroCardDp: Float = 16f

    /**
     * Album detail hero cover & Artist latest release card corner radius (dp).
     * Synchronized with `JellyZoomTransitionMath.DEFAULT_HERO_CORNER_DP` (`12f`).
     */
    const val DetailHeroDp: Float = 12f

    /** Standard album grid card & horizontal carousel artwork corner radius (dp). */
    const val GridCardDp: Float = 10f

    /** Compact list row & track artwork thumbnail corner radius (dp). */
    const val ListThumbDp: Float = 6f

    /** Up Next queue & compact header artwork thumbnail corner radius (dp). */
    const val QueueThumbDp: Float = 8f

    /** Floating MiniPlayer artwork thumbnail corner radius (dp). */
    const val MiniPlayerThumbDp: Float = 6.5f

    val HeroCardShape: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mochiG2Shape(HeroCardDp.dp)
    }
    val DetailHeroShape: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mochiG2Shape(DetailHeroDp.dp)
    }
    val GridCardShape: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mochiG2Shape(GridCardDp.dp)
    }
    val ListThumbShape: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mochiG2Shape(ListThumbDp.dp)
    }
    val QueueThumbShape: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mochiG2Shape(QueueThumbDp.dp)
    }
    val MiniPlayerThumbShape: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mochiG2Shape(MiniPlayerThumbDp.dp)
    }
}

private fun mochiG2Shape(radius: Dp): Shape = MochiRoundedRectangle(radius)

private val quantizedMochiShapeCache = ConcurrentHashMap<Int, ContinuousRoundedRectangle>(32)

/**
 * Returns a cached [MochiRoundedRectangle] quantized to `0.25.dp` steps so dynamic or animated
 * corner radii reuse identical G2 [ContinuousRoundedRectangle] instances backed by
 * [MochiContinuity] with zero per-frame allocations.
 */
fun cachedMochiRoundedRectangle(radius: Dp): ContinuousRoundedRectangle {
    val safeDp = if (radius.value.isFinite()) radius.value.coerceAtLeast(0f) else 0f
    val bucket = (safeDp * 4f).roundToInt()
    if (bucket > 2048) return MochiRoundedRectangle((bucket * 0.25f).dp)
    return quantizedMochiShapeCache[bucket] ?: MochiRoundedRectangle((bucket * 0.25f).dp).also {
        quantizedMochiShapeCache.putIfAbsent(bucket, it)
    }
}

/**
 * Global iOS 26 / Mochi G2 continuous curvature (Squircle) shape tokens backed by
 * `MochiContinuity` (`MochiRoundedRectangle` / `MochiCapsule`) for Skia GPU convex fast paths
 * and 0.5px quantized LRU outline caching.
 */
@Immutable
object AmShapes {
    // --- Standard iOS 26 / Mochi Dp Radius Tokens (§2.1) ---
    val DialogRadius: Dp = 38.dp
    val SheetTopRadius: Dp = 32.dp
    val FloatingSheetCardRadius: Dp = 26.dp
    val ContextMenuRadius: Dp = 32.dp
    val ContextMenuInnerRadius: Dp = 22.dp
    val SettingsSectionCardRadius: Dp = 26.dp
    val PopoverRadius: Dp = 26.dp
    val PreviewCardRadius: Dp = 22.dp
    val MultilineInputRadius: Dp = 24.dp
    val SearchFieldRadius: Dp = 10.dp
    val BadgeRadius: Dp = 5.dp

    /** 40~48dp list row artwork thumbnail (`6.dp`, G2). */
    val ArtworkThumb: Shape
        get() = AmArtworkRadii.ListThumbShape

    /** 52dp Now Playing Up Next queue compact header artwork (`8.dp`, G2). */
    val ArtworkQueue: Shape
        get() = AmArtworkRadii.QueueThumbShape

    /** 150~180dp grid album / playlist artwork card (`10.dp`, G2). */
    val ArtworkCard: Shape
        get() = AmArtworkRadii.GridCardShape

    /** Detail hero & full-screen Now Playing artwork (`12.dp`, G2). */
    val ArtworkHero: Shape
        get() = AmArtworkRadii.DetailHeroShape

    /** Floating MiniPlayer / Hero card container (`16.dp`, G2). */
    val MiniPlayer: Shape
        get() = AmArtworkRadii.HeroCardShape

    /** Modal alert & confirmation dialog card (`38.dp` concentric with 48dp capsule buttons + 14dp inset). */
    val Dialog: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mochiG2Shape(DialogRadius)
    }

    /** Bottom sheet top outer corner (`32.dp`, screen-corner inset). */
    val SheetTop: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mochiG2Shape(SheetTopRadius)
    }

    /** Independent floating sheet card (`26.dp`, G2). */
    val FloatingSheetCard: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mochiG2Shape(FloatingSheetCardRadius)
    }

    /** Liquid glass context / dropdown menu panel (`32.dp`, G2). */
    val ContextMenu: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mochiG2Shape(ContextMenuRadius)
    }

    /** Context menu inner row highlight & quick-action tile (`22.dp`, concentric with `32.dp` - `10.dp` inset). */
    val ContextMenuInner: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mochiG2Shape(ContextMenuInnerRadius)
    }

    /** Grouped settings & list section card (`26.dp`, `MochiListDefaults.SectionCorner`). */
    val SettingsSectionCard: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mochiG2Shape(SettingsSectionCardRadius)
    }

    /** Popover surface (`26.dp`, `MochiPopoverDefaults`). */
    val Popover: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mochiG2Shape(PopoverRadius)
    }

    /** Tip card & selection preview card (`22.dp`, `MochiSelectFrameDefaults`). */
    val PreviewCard: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mochiG2Shape(PreviewCardRadius)
    }

    /** Multi-line expanded text input field (`24.dp`, G2). */
    val MultilineInput: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mochiG2Shape(MultilineInputRadius)
    }

    /** Compact search input field (`10.dp`, G2; single-line Mochi inputs use [Capsule]). */
    val SearchField: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mochiG2Shape(SearchFieldRadius)
    }

    /** Lossless / Hi-Res audio quality micro badge (`5.dp`, G2). */
    val Badge: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        mochiG2Shape(BadgeRadius)
    }

    /** Full continuous capsule (`MochiCapsule`) for pills, buttons, dock capsules, switches, and segmented controls. */
    val Capsule: Shape
        get() = MochiCapsule

    /** Backwards-compatible alias for [Capsule] (floating tab bar, audio quality capsule, and Play/Shuffle pills). */
    val Pill: Shape
        get() = MochiCapsule
}

/**
 * G2 continuous curvature clip shapes backed by [MochiContinuity] (Skia GPU-convex paths + 0.5px
 * quantized LRU outline cache) matching [AmArtworkRadii] and [AmShapes] radii 1:1.
 */
@Immutable
object AmHardwareShapes {
    val HeroCard: Shape
        get() = AmArtworkRadii.HeroCardShape
    val DetailHero: Shape
        get() = AmArtworkRadii.DetailHeroShape
    val GridCard: Shape
        get() = AmArtworkRadii.GridCardShape
    val ListThumb: Shape
        get() = AmArtworkRadii.ListThumbShape
    val QueueThumb: Shape
        get() = AmArtworkRadii.QueueThumbShape
    val MiniPlayerThumb: Shape
        get() = AmArtworkRadii.MiniPlayerThumbShape
    val SheetTop: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
        ContinuousRoundedRectangle(
            topStart = AmShapes.SheetTopRadius,
            topEnd = AmShapes.SheetTopRadius,
            bottomEnd = 0.dp,
            bottomStart = 0.dp,
            continuity = MochiContinuity,
        )
    }
    val SettingsSectionCard: Shape
        get() = AmShapes.SettingsSectionCard
    val SearchField: Shape
        get() = AmShapes.SearchField
    val Badge: Shape
        get() = AmShapes.Badge
    val Capsule: Shape
        get() = MochiCapsule
}

/**
 * Preserves G2 continuous shapes backed by [MochiContinuity] ([ContinuousRoundedRectangle],
 * [MochiCapsule]) without downgrading them to circular arcs, and upgrades plain
 * [RoundedCornerShape], [CircleShape], or default-continuity [ContinuousRoundedRectangle] instances
 * to [MochiContinuity] G2 shapes for GPU-convex clipping and cached outlines.
 */
fun Shape.toHardwareClipShape(): Shape = when {
    this === RectangleShape -> this
    this === MochiCapsule -> this
    this == ContinuousCapsule -> MochiCapsule
    this is ContinuousRoundedRectangle -> {
        if (continuity === MochiContinuity) this else copy(continuity = MochiContinuity)
    }
    this == CircleShape -> MochiCapsule
    this is RoundedCornerShape -> ContinuousRoundedRectangle(
        topStart = topStart,
        topEnd = topEnd,
        bottomEnd = bottomEnd,
        bottomStart = bottomStart,
        continuity = MochiContinuity,
    )
    else -> this
}

/**
 * Computes the concentric inner corner radius `max(outer - inset, minimum)` per iOS 26 / [MochiConcentric].
 */
fun amConcentricInnerRadius(
    outer: Dp,
    inset: Dp,
    minimum: Dp = MochiConcentric.Minimum,
): Dp = MochiConcentric.inner(outer = outer, inset = inset, minimum = minimum)

/**
 * Builds a G2 `MochiRoundedRectangle` concentric with an outer container of radius [outer]
 * and uniform [inset].
 */
fun amConcentricShape(
    outer: Dp,
    inset: Dp,
    minimum: Dp = MochiConcentric.Minimum,
): Shape = MochiRoundedRectangle(
    MochiConcentric.inner(outer = outer, inset = inset, minimum = minimum),
)

/**
 * Provides the concentric inner corner radius (`outer - padding`) to descendant composables via
 * [MochiConcentricContainer].
 */
@Composable
fun AmConcentricContainer(
    corner: Dp,
    padding: Dp,
    content: @Composable () -> Unit,
) {
    MochiConcentricContainer(corner = corner, padding = padding, content = content)
}

/**
 * Reads the current [MochiConcentric] shape inside an [AmConcentricContainer] / [MochiConcentricContainer],
 * falling back to [fallback] when outside any concentric container.
 */
@Composable
@ReadOnlyComposable
fun amCurrentConcentricShape(
    fallback: Dp = 16.dp,
    extraInset: Dp = 0.dp,
): Shape = MochiConcentric.shape(fallback = fallback, extraInset = extraInset)

/**
 * Theme-scoped wrapper exposing [AmShapes] through `AmTheme.shapes`.
 */
@Immutable
data class AmShapeTokens(
    val artworkThumb: Shape = AmShapes.ArtworkThumb,
    val artworkQueue: Shape = AmShapes.ArtworkQueue,
    val artworkCard: Shape = AmShapes.ArtworkCard,
    val artworkHero: Shape = AmShapes.ArtworkHero,
    val miniPlayer: Shape = AmShapes.MiniPlayer,
    val contextMenu: Shape = AmShapes.ContextMenu,
    val searchField: Shape = AmShapes.SearchField,
    val pill: Shape = AmShapes.Pill,
    val dialog: Shape = AmShapes.Dialog,
    val sheetTop: Shape = AmShapes.SheetTop,
    val floatingSheetCard: Shape = AmShapes.FloatingSheetCard,
    val contextMenuInner: Shape = AmShapes.ContextMenuInner,
    val settingsSectionCard: Shape = AmShapes.SettingsSectionCard,
    val popover: Shape = AmShapes.Popover,
    val previewCard: Shape = AmShapes.PreviewCard,
    val badge: Shape = AmShapes.Badge,
    val capsule: Shape = AmShapes.Capsule,
)

val DefaultAmShapes: AmShapeTokens by lazy(LazyThreadSafetyMode.PUBLICATION) { AmShapeTokens() }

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
