package com.amplayer.navidrome.ui.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.jelly.JellyPhysics
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import com.amplayer.navidrome.core.jelly.JellyZoomFrame
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.jelly.JellyZoomTransitionMath
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.model.Album
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Optional bottom-aligned editorial caption metadata carried by portrait featured cards
 * (such as Home "为你精选" `HeroAlbumCard`) so the zoom transition smoothly cross-fades the
 * card's bottom gradient scrim, genre badge, title, subtitle, and play button instead of
 * hiding them in a single abrupt frame.
 */
@Immutable
data class AlbumZoomEditorialOverlay(
    val genreLabel: String,
    val title: String,
    val subtitle: String,
)

/**
 * Stable per-screen identity token binding a browse screen's floating top chrome
 * (`AmTopProgressiveScrim` + `DetailCornerTopBar` / `AmPinnedGlassTopBar`) to the album cards
 * inside that exact screen instance so [AlbumZoomTransitionHost] Layer D can seamlessly proxy
 * the entire top chrome above the expanding/shrinking card without cross-screen collisions.
 */
@Stable
class AlbumZoomTopChromeKey

/**
 * Live-recorded GPU layer state for a source screen's floating top chrome while proxied to
 * [AlbumZoomTransitionHost] Layer D (`zIndex = 1.8f`).
 *
 * Pre-recorded during resting draws so Open Frame 0 has zero composition/recording blackout and
 * frozen while proxied (unless the user scrolls Layer 0 underneath or viewport size changes) so
 * Liquid Glass buttons keep pristine artwork-refracted tint across Open and Close Landing.
 */
@Stable
internal class AlbumZoomSourceTopChromeState(
    val layer: GraphicsLayer,
) {
    var originInRoot: Offset by mutableStateOf(Offset.Zero)
    var hasRecorded: Boolean by mutableStateOf(false)
    var recordedSize: IntSize = IntSize.Zero
}

/**
 * Snapshot of the tapped album tile's root-space geometry on Home, Library, or Artist Detail.
 *
 * [boundsInRoot] always holds the full, unclipped artwork rectangle (`positionInRoot + size`) so
 * partially off-screen cards keep their true aspect ratio during open/close. [visibleBoundsInRoot]
 * records the ancestor-clipped visible slice (`coords.boundsInRoot()`) so interior scroll-container
 * clips (e.g. a grid below a pinned top bar) hand off cleanly without flicker.
 */
@Immutable
data class AlbumZoomAnchor(
    val sourceKey: String,
    val boundsInRoot: Rect,
    val cornerRadiusDp: Float = AmArtworkRadii.DetailHeroDp,
    val visibleBoundsInRoot: Rect? = null,
    val editorialOverlay: AlbumZoomEditorialOverlay? = null,
    val topChromeKey: AlbumZoomTopChromeKey? = null,
)

/**
 * Zero-recomposition ref holder for a single album card's root-space artwork bounds.
 * Stores [LayoutCoordinates] lazily during scroll and resolves root-space geometry on demand
 * when tapped, avoiding per-frame coordinate tree walks.
 */
@Stable
class AlbumTileBoundsRef {
    var boundsInRoot: Rect? = null
    var visibleBoundsInRoot: Rect? = null
    internal var rawVisibleBoundsInRoot: Rect? = null
    internal var coordinates: LayoutCoordinates? = null
    internal var topOcclusionPxProvider: (() -> Float)? = null
    internal var topChromeKey: AlbumZoomTopChromeKey? = null

    fun toAnchor(
        sourceKey: String,
        cornerRadiusDp: Float = AmArtworkRadii.DetailHeroDp,
        editorialOverlay: AlbumZoomEditorialOverlay? = null,
    ): AlbumZoomAnchor? {
        val chromeKey = topChromeKey
        val coords = coordinates?.takeIf { it.isAttached }
        if (coords != null) {
            val unclipped = coords.unclippedBoundsInRoot()
            if (!unclipped.isEmpty) {
                val rawVisible = coords.boundsInRoot().takeIf { !it.isEmpty }
                val effectiveVisible = applyTopOcclusionToVisibleRect(
                    unclippedBoundsInRoot = unclipped,
                    visibleBoundsInRoot = rawVisible,
                    topOcclusionBottomPx = topOcclusionPxProvider?.invoke() ?: 0f,
                )
                boundsInRoot = unclipped
                rawVisibleBoundsInRoot = rawVisible
                visibleBoundsInRoot = effectiveVisible
                return AlbumZoomAnchor(
                    sourceKey = sourceKey,
                    boundsInRoot = unclipped,
                    cornerRadiusDp = cornerRadiusDp,
                    visibleBoundsInRoot = effectiveVisible,
                    editorialOverlay = editorialOverlay,
                    topChromeKey = chromeKey,
                )
            }
        }
        val full = boundsInRoot?.takeIf { !it.isEmpty } ?: return null
        val baseVisible = rawVisibleBoundsInRoot ?: visibleBoundsInRoot
        val effectiveVisible = applyTopOcclusionToVisibleRect(
            unclippedBoundsInRoot = full,
            visibleBoundsInRoot = baseVisible,
            topOcclusionBottomPx = topOcclusionPxProvider?.invoke() ?: 0f,
        )
        return AlbumZoomAnchor(
            sourceKey = sourceKey,
            boundsInRoot = full,
            cornerRadiusDp = cornerRadiusDp,
            visibleBoundsInRoot = effectiveVisible,
            editorialOverlay = editorialOverlay,
            topChromeKey = chromeKey,
        )
    }
}

/**
 * Provides the root-space bottom Y coordinate (`px`) of an active opaque pinned sibling top bar
 * occluding scrolling album cards beneath it. Screens using transparent `AmTopProgressiveScrim`
 * keep the default `{ 0f }` and instead supply [LocalAlbumZoomTopChromeKey].
 */
val LocalAlbumZoomTopOcclusionPx: ProvidableCompositionLocal<() -> Float> =
    compositionLocalOf { { 0f } }

/**
 * Provides the per-screen [AlbumZoomTopChromeKey] whose floating top chrome (`AmTopProgressiveScrim`
 * plus floating `<` / inline title / `排序` / `[ ☆ | ••• ]` / server pill / avatar controls) is
 * proxied to [AlbumZoomTransitionHost] Layer D (`zIndex = 1.8f`) during album zoom open/close.
 */
val LocalAlbumZoomTopChromeKey: ProvidableCompositionLocal<AlbumZoomTopChromeKey?> =
    compositionLocalOf { null }

internal fun applyTopOcclusionToVisibleRect(
    unclippedBoundsInRoot: Rect,
    visibleBoundsInRoot: Rect?,
    topOcclusionBottomPx: Float,
): Rect? {
    val sanitizedVisible = visibleBoundsInRoot?.takeIf { !it.isEmpty }
    val base = sanitizedVisible ?: unclippedBoundsInRoot
    if (base.isEmpty || !topOcclusionBottomPx.isFinite() || topOcclusionBottomPx <= 0f) {
        return sanitizedVisible
    }
    val clampedTop = maxOf(base.top, topOcclusionBottomPx)
    if (clampedTop <= base.top + 0.5f || clampedTop >= base.bottom - 1f) {
        return sanitizedVisible
    }
    return base.copy(top = clampedTop)
}

internal fun computeUnclippedBoundsInRoot(
    topLeft: Offset,
    bottomRight: Offset,
): Rect {
    if (
        !topLeft.x.isFinite() || !topLeft.y.isFinite() ||
        !bottomRight.x.isFinite() || !bottomRight.y.isFinite()
    ) {
        return Rect.Zero
    }
    val left = minOf(topLeft.x, bottomRight.x)
    val top = minOf(topLeft.y, bottomRight.y)
    val right = maxOf(topLeft.x, bottomRight.x)
    val bottom = maxOf(topLeft.y, bottomRight.y)
    if (right - left <= 0f || bottom - top <= 0f) return Rect.Zero
    return Rect(left = left, top = top, right = right, bottom = bottom)
}

internal fun LayoutCoordinates.unclippedBoundsInRoot(): Rect {
    val w = size.width.toFloat()
    val h = size.height.toFloat()
    if (w <= 0f || h <= 0f) return Rect.Zero
    return computeUnclippedBoundsInRoot(
        topLeft = localToRoot(Offset.Zero),
        bottomRight = localToRoot(Offset(w, h)),
    )
}

internal fun shouldUseScrolledHeroClose(
    phase: JellyZoomPhase,
    isHeroArtworkComposed: Boolean,
    heroArtworkBounds: Rect?,
    viewportHeightPx: Float,
    visibleTopBoundaryPx: Float,
): Boolean {
    if (phase == JellyZoomPhase.OPENING) return false
    if (!isHeroArtworkComposed) return true
    val hero = heroArtworkBounds?.takeIf { !it.isEmpty } ?: return false
    val topBoundary = if (visibleTopBoundaryPx.isFinite()) visibleTopBoundaryPx.coerceAtLeast(0f) else 0f
    val bottomBoundary = if (viewportHeightPx.isFinite()) viewportHeightPx.coerceAtLeast(1f) else Float.MAX_VALUE
    return hero.top < topBoundary - 1f || hero.bottom > bottomBoundary + 1f
}

/**
 * C1 smoothstep shadow ramp (`0.18f -> 1.0f`) shared by [AlbumZoomTransitionHost]'s flying cover
 * and [AlbumDetailScreen]'s settled hero cover so the analytical Gaussian drop shadow blooms
 * smoothly during open, contracts cleanly during drag/close, and hands off pixel-identically.
 */
internal fun computeAlbumHeroShadowStrength(progress: Float): Float {
    val safe = if (progress.isFinite()) progress else 0f
    val t = ((safe - 0.18f) / 0.82f).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/**
 * Strict mutual-exclusion guard for [AlbumZoomTransitionHost] Layer C vs [AlbumDetailScreen]
 * Gaussian drop shadow across the overlap handoff window where both `isHeroArtworkVisible` and
 * `isSharedArtworkVisible` are true: guarantees exactly 1.0x shadow on every frame (never 0x or 2x).
 */
internal fun shouldHideAlbumHeroShadow(
    isSessionActive: Boolean,
    isHandingOffToNavPush: Boolean,
    isSharedArtworkVisible: Boolean,
): Boolean = isSessionActive && !isHandingOffToNavPush && isSharedArtworkVisible

/**
 * Smooth top-bar (`<` / `↑` / `...`) opacity curve:
 * - Opening: fades in smoothly across `p ∈ [0.55, 0.92]`.
 * - Dragging / Canceling / Closing: fades out smoothly across `p ∈ [0.96, 0.72]` (zero 1-frame pop).
 */
internal fun computeAlbumTopChromeAlpha(
    phase: JellyZoomPhase,
    progress: Float,
    settledHandoffLatched: Boolean,
    isHandingOffToNavPush: Boolean,
): Float {
    if (isHandingOffToNavPush || (phase == JellyZoomPhase.SETTLED && settledHandoffLatched)) return 1f
    val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    return when (phase) {
        JellyZoomPhase.OPENING -> JellyPhysics.smoothstep(((p - 0.55f) / 0.37f).coerceIn(0f, 1f))
        JellyZoomPhase.DRAGGING,
        JellyZoomPhase.CANCELING,
        JellyZoomPhase.CLOSING -> JellyPhysics.smoothstep(((p - 0.72f) / 0.24f).coerceIn(0f, 1f))
        JellyZoomPhase.SETTLED -> 1f
    }
}

/**
 * Smooth detail content (title / action buttons / tracklist) opacity curve:
 * - Dragging / Canceling / Closing: fades out early across `p ∈ [0.94, 0.58]` so text dissolves
 *   gracefully before the card backing tucks behind the flying artwork.
 */
internal fun computeAlbumDetailContentAlpha(
    phase: JellyZoomPhase,
    progress: Float,
    settledHandoffLatched: Boolean,
    isHandingOffToNavPush: Boolean,
    baseDetailAlpha: Float,
): Float {
    if (isHandingOffToNavPush || (phase == JellyZoomPhase.SETTLED && settledHandoffLatched)) return 1f
    val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    return when (phase) {
        JellyZoomPhase.DRAGGING,
        JellyZoomPhase.CANCELING,
        JellyZoomPhase.CLOSING -> JellyPhysics.smoothstep(((p - 0.58f) / 0.36f).coerceIn(0f, 1f))
        JellyZoomPhase.OPENING -> baseDetailAlpha
        JellyZoomPhase.SETTLED -> 1f
    }
}

internal val HERO_EDITORIAL_BLUR_RADIUS_DP = 10.dp
internal const val HERO_EDITORIAL_BLUR_DOWNSCALE: Float = 0.5f
internal const val HERO_BOTTOM_BLUR_STRIP_FRACTION: Float = 0.54f
internal const val HERO_BOTTOM_BLUR_MASK_ONSET_LOCAL_FRACTION: Float = 0.22f
internal const val HERO_SOURCE_OVERLAY_FADE_END_PROGRESS: Float = 0.44f

@Immutable
internal data class HeroBottomBlurStripLayout(
    val stripHeightPx: Int,
    val stripTopPx: Int,
    val childOffsetYPx: Int,
    val maskOnsetMarginPx: Float,
)

/**
 * Computes exact pixel placement for the bottom-strip blurred artwork slice so the full-card
 * `ContentScale.Crop` image aligns 1:1 with the sharp artwork behind it while restricting the
 * GPU `RenderEffect` node to the bottom [stripFraction] of the card.
 */
internal fun computeHeroBottomBlurStripLayout(
    fullHeightPx: Int,
    stripFraction: Float = HERO_BOTTOM_BLUR_STRIP_FRACTION,
    maskOnsetLocalFraction: Float = HERO_BOTTOM_BLUR_MASK_ONSET_LOCAL_FRACTION,
): HeroBottomBlurStripLayout {
    val safeFullH = fullHeightPx.coerceAtLeast(1)
    val safeFraction = if (stripFraction.isFinite()) {
        stripFraction.coerceIn(0.1f, 1f)
    } else {
        HERO_BOTTOM_BLUR_STRIP_FRACTION
    }
    val stripH = (safeFullH * safeFraction).roundToInt().coerceIn(1, safeFullH)
    val stripTop = safeFullH - stripH
    val onsetLocal = if (maskOnsetLocalFraction.isFinite()) {
        maskOnsetLocalFraction.coerceIn(0f, 1f)
    } else {
        0f
    }
    return HeroBottomBlurStripLayout(
        stripHeightPx = stripH,
        stripTopPx = stripTop,
        childOffsetYPx = -stripTop,
        maskOnsetMarginPx = stripH * onsetLocal,
    )
}

internal fun <K> resolvePreferredMemoryCacheKey(
    candidateKeys: List<String>,
    availableKeys: Collection<K>,
    keyNameOf: (K) -> String,
    isExactEmptyExtras: (K) -> Boolean,
    pixelAreaOf: (K) -> Long,
): K? {
    for (candidate in candidateKeys) {
        if (candidate.isBlank()) continue
        var bestKey: K? = null
        var bestArea = -1L
        var bestIsExact = false
        for (entry in availableKeys) {
            if (keyNameOf(entry) != candidate) continue
            val area = pixelAreaOf(entry).coerceAtLeast(0L)
            val exact = isExactEmptyExtras(entry)
            if (bestKey == null || area > bestArea || (area == bestArea && exact && !bestIsExact)) {
                bestKey = entry
                bestArea = area
                bestIsExact = exact
            }
        }
        if (bestKey != null) return bestKey
    }
    return null
}

/**
 * Unified C1-smooth editorial + bottom-blur overlay opacity curve shared across OPENING and
 * CLOSING so the blur dissolves smoothly over ~62ms on Open (`p: 0 -> 0.44`), materializes
 * smoothly over the closing landing approach (`p: 0.44 -> 0`), reaches exact `1.0f` at `p = 0`,
 * stays strictly `0f` during `DRAGGING` / `CANCELING` / `SETTLED`, and has zero alpha jump on
 * mid-flight `CLOSING <-> OPENING` reversals.
 */
internal fun computeHeroSourceOverlayAlpha(
    phase: JellyZoomPhase,
    progress: Float,
    settledHandoffLatched: Boolean,
    sharedArtworkAlpha: Float,
    baseSourceOverlayAlpha: Float,
): Float {
    val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    val artAlpha = if (sharedArtworkAlpha.isFinite()) sharedArtworkAlpha.coerceIn(0f, 1f) else 0f
    return when {
        settledHandoffLatched && phase == JellyZoomPhase.SETTLED -> 0f
        phase == JellyZoomPhase.DRAGGING || phase == JellyZoomPhase.CANCELING -> 0f
        phase == JellyZoomPhase.OPENING || phase == JellyZoomPhase.CLOSING ->
            (1f - JellyPhysics.smoothstep((p / HERO_SOURCE_OVERLAY_FADE_END_PROGRESS).coerceIn(0f, 1f))) * artAlpha
        else -> baseSourceOverlayAlpha
    }
}

internal const val SOURCE_TOP_CHROME_FADE_END_PROGRESS: Float = 0.44f
internal const val SOURCE_TOP_CHROME_SCROLL_DRIFT_THRESHOLD_PX: Float = 2f

/**
 * Pure decision helper controlling when a proxied source top-chrome [GraphicsLayer] should
 * re-record vs stay frozen on its pristine pre-tap artwork-refracted snapshot:
 * - While proxied with no Layer-0 scroll (`hasScrolledSource == false`) and matching size,
 *   returns `false` so `hiddenSourceKey` blanking the tapped card never turns glass buttons white.
 * - Returns `true` if no snapshot exists yet, viewport size changed, or the user actively scrolled
 *   Layer 0 underneath (`> 2px` anchor drift) during interruptible `CLOSING`.
 */
internal fun shouldReRecordProxiedTopChrome(
    hasRecorded: Boolean,
    recordedSize: IntSize,
    currentSize: IntSize,
    hasScrolledSource: Boolean,
): Boolean {
    if (currentSize.width <= 0 || currentSize.height <= 0) return false
    if (!hasRecorded) return true
    if (recordedSize != currentSize) return true
    return hasScrolledSource
}

/**
 * Returns `true` iff the active source card has scrolled away from its open-time anchor rect by
 * more than [thresholdPx] (e.g. during interruptible `CLOSING` scrolling).
 */
internal fun hasSourceAnchorScrolled(
    initialBoundsInRoot: Rect?,
    liveBoundsInRoot: Rect?,
    thresholdPx: Float = SOURCE_TOP_CHROME_SCROLL_DRIFT_THRESHOLD_PX,
): Boolean {
    if (initialBoundsInRoot == null || liveBoundsInRoot == null) return false
    if (initialBoundsInRoot.isEmpty || liveBoundsInRoot.isEmpty) return false
    val safeThreshold = if (thresholdPx.isFinite()) thresholdPx.coerceAtLeast(0f) else SOURCE_TOP_CHROME_SCROLL_DRIFT_THRESHOLD_PX
    return abs(liveBoundsInRoot.top - initialBoundsInRoot.top) > safeThreshold ||
        abs(liveBoundsInRoot.left - initialBoundsInRoot.left) > safeThreshold
}

/**
 * Unified C1-smooth opacity curve for the proxied source screen's floating top chrome (both
 * `AmTopProgressiveScrim` and floating top-bar controls) rendered in [AlbumZoomTransitionHost]
 * Layer D (`zIndex = 1.8f`):
 * - Fades `1 -> 0` smoothly across `p ∈ [0.00, 0.44]` on Open and `0 -> 1` across `p ∈ [0.44, 0.00]`
 *   on Close, reaching exact `1.0f` at `p = 0` for zero-delta Frame-0 and `clearState()` handoffs.
 * - Strictly disjoint from `AlbumDetailScreen`'s own [computeAlbumTopChromeAlpha] (`[0.55, 0.92]`
 *   Open / `[0.72, 0.96]` Close/Drag) so source and destination top controls never collide.
 * - Continuous with `0.000` jump across `CLOSING <-> OPENING` reversals and `DRAGGING -> CLOSING`
 *   / `DRAGGING -> CANCELING`.
 * - During [isOffscreenDissolving], smoothly recovers to `1f` as [dissolveAlpha] falls `1 -> 0`
 *   so `clearState()` never pops the top chrome back in.
 */
internal fun computeZoomSourceTopChromeAlpha(
    phase: JellyZoomPhase,
    progress: Float,
    settledHandoffLatched: Boolean,
    isHandingOffToNavPush: Boolean,
    isOffscreenDissolving: Boolean = false,
    dissolveAlpha: Float = 1f,
): Float {
    if (isHandingOffToNavPush) return 0f
    val safeDissolve = if (dissolveAlpha.isFinite()) dissolveAlpha.coerceIn(0f, 1f) else 1f
    val base = when {
        phase == JellyZoomPhase.SETTLED -> 0f
        settledHandoffLatched && progress >= 0.999f -> 0f
        else -> {
            val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
            val t = (p / SOURCE_TOP_CHROME_FADE_END_PROGRESS).coerceIn(0f, 1f)
            1f - JellyPhysics.smoothstep(t)
        }
    }
    return if (isOffscreenDissolving) {
        maxOf(base, 1f - safeDissolve).coerceIn(0f, 1f)
    } else {
        base
    }
}

/**
 * Refines [JellyZoomFrame] in `:app` for seamless portrait-card (`HeroAlbumCard`) drag-dismiss
 * aspect interpolation, tight backing-shell collapse, smooth top-bar/content fades, and
 * synchronized editorial/blur overlay crossfades without altering `:core:jelly`.
 */
internal fun refineZoomFrameForHost(
    baseFrame: JellyZoomFrame,
    phase: JellyZoomPhase,
    rawProgress: Float,
    offsetPx: Offset,
    sourceRect: Rect,
    heroRect: Rect,
    fullRect: Rect,
    closingOriginRect: Rect?,
    closingOriginCornerPx: Float?,
    sourceCornerDp: Float,
    targetHeroCornerDp: Float,
    densityPxPerDp: Float,
    settledHandoffLatched: Boolean,
    isHandingOffToNavPush: Boolean,
): JellyZoomFrame {
    val p = if (rawProgress.isFinite()) rawProgress.coerceIn(0f, 1f) else 0f
    val dp = densityPxPerDp.coerceAtLeast(1f)
    val refinedTopChrome = computeAlbumTopChromeAlpha(
        phase = phase,
        progress = p,
        settledHandoffLatched = settledHandoffLatched,
        isHandingOffToNavPush = isHandingOffToNavPush,
    )
    val refinedDetailAlpha = computeAlbumDetailContentAlpha(
        phase = phase,
        progress = p,
        settledHandoffLatched = settledHandoffLatched,
        isHandingOffToNavPush = isHandingOffToNavPush,
        baseDetailAlpha = baseFrame.detailContentAlpha,
    )
    val refinedSourceOverlayAlpha = computeHeroSourceOverlayAlpha(
        phase = phase,
        progress = p,
        settledHandoffLatched = settledHandoffLatched,
        sharedArtworkAlpha = baseFrame.sharedArtworkAlpha,
        baseSourceOverlayAlpha = baseFrame.sourceOverlayAlpha,
    )

    if (phase != JellyZoomPhase.CLOSING || closingOriginRect == null || closingOriginRect.isEmpty) {
        return baseFrame.copy(
            topChromeAlpha = refinedTopChrome,
            detailContentAlpha = refinedDetailAlpha,
            sourceOverlayAlpha = refinedSourceOverlayAlpha,
        )
    }

    // Drag-dismiss CLOSING: interpolate artwork directly from the exact release-time hero rect to
    // the exact sourceRect (including non-1:1 portrait HeroAlbumCard aspect ratio) while tightening
    // the backing shell cleanly onto the artwork by p = 0.30 so no empty backing box or jump appears.
    val fullW = fullRect.width.coerceAtLeast(1f)
    val originW = closingOriginRect.width.coerceAtLeast(1f)
    val releaseContentScale = (originW / fullW).coerceIn(0.12f, 1f)
    val releaseHeroW = (heroRect.width * releaseContentScale).coerceAtLeast(1f)
    val releaseHeroH = (heroRect.height * releaseContentScale).coerceAtLeast(1f)
    val releaseHeroCX = closingOriginRect.center.x + (heroRect.center.x - fullRect.center.x) * releaseContentScale
    val releaseHeroTop = closingOriginRect.top + (heroRect.top - fullRect.top) * releaseContentScale
    val releaseHeroRect = Rect(
        left = releaseHeroCX - releaseHeroW * 0.5f,
        top = releaseHeroTop,
        right = releaseHeroCX + releaseHeroW * 0.5f,
        bottom = releaseHeroTop + releaseHeroH,
    )

    val t = JellyPhysics.smoothstep(p)
    val dx = if (offsetPx.x.isFinite()) offsetPx.x else 0f
    val dy = if (offsetPx.y.isFinite()) offsetPx.y else 0f
    val releaseArtLocalOffsetX = releaseHeroRect.center.x - closingOriginRect.center.x
    val releaseArtLocalOffsetY = releaseHeroRect.center.y - closingOriginRect.center.y

    val artW = lerp(sourceRect.width.coerceAtLeast(1f), releaseHeroRect.width, t).coerceAtLeast(1f)
    val artH = lerp(sourceRect.height.coerceAtLeast(1f), releaseHeroRect.height, t).coerceAtLeast(1f)
    val artCX = sourceRect.center.x + dx + releaseArtLocalOffsetX * t
    val artCY = sourceRect.center.y + dy + releaseArtLocalOffsetY * t
    val refinedArtworkRect = Rect(
        left = artCX - artW * 0.5f,
        top = artCY - artH * 0.5f,
        right = artCX + artW * 0.5f,
        bottom = artCY + artH * 0.5f,
    )

    val marginT = JellyPhysics.smoothstep(((p - 0.30f) / 0.70f).coerceIn(0f, 1f))
    val marginL = (releaseHeroRect.left - closingOriginRect.left).coerceAtLeast(0f)
    val marginTop = (releaseHeroRect.top - closingOriginRect.top).coerceAtLeast(0f)
    val marginR = (closingOriginRect.right - releaseHeroRect.right).coerceAtLeast(0f)
    val marginB = (closingOriginRect.bottom - releaseHeroRect.bottom).coerceAtLeast(0f)
    val refinedContainerRect = Rect(
        left = refinedArtworkRect.left - marginL * marginT,
        top = refinedArtworkRect.top - marginTop * marginT,
        right = refinedArtworkRect.right + marginR * marginT,
        bottom = refinedArtworkRect.bottom + marginB * marginT,
    )
    val refinedArtworkCornerDp = lerp(
        sourceCornerDp.coerceAtLeast(0f),
        targetHeroCornerDp.coerceAtLeast(0f) * releaseContentScale,
        t,
    )
    val artCornerPx = refinedArtworkCornerDp * dp
    val startContainerCornerPx = (closingOriginCornerPx ?: baseFrame.containerCornerRadiusPx).coerceAtLeast(artCornerPx)
    val refinedContainerCornerPx = lerp(artCornerPx, startContainerCornerPx, marginT)
        .coerceIn(0f, minOf(refinedContainerRect.width, refinedContainerRect.height) * 0.5f)
    val refinedCardBgAlpha = JellyPhysics.smoothstep(((p - 0.18f) / 0.24f).coerceIn(0f, 1f))
    val refinedContentScale = (refinedContainerRect.width / fullW).coerceIn(0.12f, 1f)

    return baseFrame.copy(
        containerRect = refinedContainerRect,
        containerCornerRadiusPx = refinedContainerCornerPx,
        contentScale = refinedContentScale,
        artworkRect = refinedArtworkRect,
        artworkCornerDp = refinedArtworkCornerDp,
        detailContentAlpha = refinedDetailAlpha,
        topChromeAlpha = refinedTopChrome,
        cardBackgroundAlpha = refinedCardBgAlpha,
        sourceOverlayAlpha = refinedSourceOverlayAlpha,
    )
}

private fun rectMaxDelta(a: Rect, b: Rect): Float = maxOf(
    abs(a.left - b.left),
    abs(a.top - b.top),
    abs(a.right - b.right),
    abs(a.bottom - b.bottom),
)

private fun optionalRectMaxDelta(a: Rect?, b: Rect?): Float = when {
    a == null && b == null -> 0f
    a == null || b == null -> Float.MAX_VALUE
    else -> rectMaxDelta(a, b)
}

/**
 * Provides the active [AlbumZoomController] to Home, Artist Detail, and Album Detail screens
 * without passing extra boilerplate through unrelated intermediate hosts.
 */
val LocalAlbumZoomController: ProvidableCompositionLocal<AlbumZoomController?> =
    compositionLocalOf { null }

/**
 * 120Hz zero-recomposition state controller driving source-tile <-> full-screen Album zoom
 * transitions, interactive 2D cover-area swipe-to-dismiss, fling-overshoot curved return,
 * interruptible closing (instant scrolling & opening another/same album mid-close), and
 * zero-flash parallax push handoff when navigating from a zoomed album to an artist page.
 */
@Stable
class AlbumZoomController(
    private val scope: CoroutineScope,
    internal var timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE,
    private val awaitNextFrame: suspend () -> Unit = { withFrameNanos { } },
) {
    private val progressAnim = Animatable(0f)
    private val offsetXAnim = Animatable(0f)
    private val offsetYAnim = Animatable(0f)
    private val dissolveAlphaAnim = Animatable(1f)

    private var transitionEpoch by mutableLongStateOf(0L)
    private var activeAnimationEpoch by mutableLongStateOf(0L)
    private var pendingInitialProgress by mutableFloatStateOf(0f)
    private var pendingInitialOffsetX by mutableFloatStateOf(0f)
    private var pendingInitialOffsetY by mutableFloatStateOf(0f)
    private var pendingInitialOffset: Offset
        get() = Offset(pendingInitialOffsetX, pendingInitialOffsetY)
        set(value) {
            pendingInitialOffsetX = value.x
            pendingInitialOffsetY = value.y
        }
    private var activeJob: Job? = null
    private var dragSnapJob: Job? = null
    private var dissolveJob: Job? = null

    var activeAlbum: Album? by mutableStateOf(null)
        private set

    var activeAnchor: AlbumZoomAnchor? by mutableStateOf(null)
        private set

    /** Live unclipped root-space bounds reported by the active source card's `albumZoomSourceArtwork`. */
    var liveActiveAnchorBoundsInRoot: Rect? by mutableStateOf(null)
        private set

    /** Live ancestor-clipped visible bounds reported by the active source card. */
    var liveActiveAnchorVisibleBoundsInRoot: Rect? by mutableStateOf(null)
        private set

    var phase: JellyZoomPhase by mutableStateOf(JellyZoomPhase.SETTLED)
        private set

    var settledHandoffLatched: Boolean by mutableStateOf(false)
        private set

    /** Live root-space hero artwork rect reported by the hosted [AlbumDetailScreen]. */
    var heroArtworkBoundsInRoot: Rect? by mutableStateOf(null)
        internal set

    /** Monotonically incremented per fresh [open] session so hosted detail/image slots reset cleanly. */
    var openSessionId: Long by mutableLongStateOf(0L)
        private set

    /** True while `AlbumDetailScreen`'s `item(key = "album_hero")` is currently in composition. */
    internal var isHeroArtworkComposed: Boolean = false
        private set

    /** Tracks whether the source album card in Layer 0 is still mounted (false once recycled). */
    internal var isSourceArtworkComposed: Boolean = true
        private set

    /** Latched on [dismissWithSpring] when the detail hero cover is scrolled out of or occluded by the top bar. */
    var closingFromScrolledHero: Boolean by mutableStateOf(false)
        private set

    /** Latched on [dismissWithSpring] when back is pressed mid-flight during OPENING for exact C0 reversal. */
    var closingFromMidOpen: Boolean by mutableStateOf(false)
        private set

    /** Latched on [open] when re-opening the same album mid-flight during a tight normal close. */
    var reversingFromTightClose: Boolean by mutableStateOf(false)
        private set

    /** True while a closing flight is dissolving smoothly because its source card scrolled off-screen or recycled. */
    var isOffscreenDissolving: Boolean by mutableStateOf(false)
        private set

    /** Exact dragged card rect captured at finger-lift for C0/C1-continuous fling dismiss. */
    var closingOriginRect: Rect? by mutableStateOf(null)
        private set

    /** Exact dragged card corner radius captured at finger-lift for C0-continuous fling dismiss. */
    var closingOriginCornerPx: Float? by mutableStateOf(null)
        private set

    /**
     * Non-null while this live settled zoomed album is serving as the outgoing parallax sheet
     * underneath an incoming `IosParallaxNavHost` PUSH transition (e.g. zoomed Album -> Artist).
     */
    var navPushHandoffTargetEntryId: Long? by mutableStateOf(null)
        private set

    /** Live 120Hz progress provider wired by [IosParallaxNavHost] for parallax push handoff. */
    internal var navPushProgressProvider: (() -> Float)? by mutableStateOf(null)

    /** Host layout metrics updated in-place by [AlbumZoomTransitionHost] (0 recompositions). */
    internal var hostViewportSize: Size = Size.Zero
    internal var hostOriginInRoot: Offset = Offset.Zero
    internal var screenCornerRadiusPx: Float = 0f
    internal var heroVisibleTopBoundaryPx: Float = 0f

    /** True while [AlbumZoomTransitionHost] is mounted in the tree and able to replay Layer D. */
    internal var isHostComposed: Boolean by mutableStateOf(false)

    /**
     * Active decoded cover painter published by [AlbumZoomTransitionHost] for the current zoom
     * session (cleared on [clearState]) so source top-bar `LiquidBackdrop`s can patch the blanked
     * card slot strictly inside their offscreen `GraphicsLayer` with zero white-hole refraction.
     */
    internal var activeCoverPainter: Painter? by mutableStateOf(null)

    private val backdropPatchClipPath = Path()

    /** Live already-decoded painters registered by mounted source cards (cleared on dispose). */
    private val sourceCoverPainters = HashMap<String, Painter>()

    /** Live top-chrome proxy layers registered by mounted source browse screens (cleared on dispose). */
    private val sourceTopChromes = HashMap<AlbumZoomTopChromeKey, AlbumZoomSourceTopChromeState>()
    private var sourceTopChromeVersion: Int by mutableIntStateOf(0)

    internal fun registerSourceCoverPainter(sourceKey: String, painter: Painter?) {
        if (painter == null) {
            sourceCoverPainters.remove(sourceKey)
        } else {
            sourceCoverPainters[sourceKey] = painter
        }
    }

    internal fun resolveSourceCoverPainter(sourceKey: String): Painter? =
        sourceCoverPainters[sourceKey]

    internal fun registerSourceTopChrome(
        key: AlbumZoomTopChromeKey,
        state: AlbumZoomSourceTopChromeState,
    ) {
        sourceTopChromes[key] = state
        sourceTopChromeVersion += 1
    }

    internal fun unregisterSourceTopChrome(
        key: AlbumZoomTopChromeKey,
        state: AlbumZoomSourceTopChromeState,
    ) {
        if (sourceTopChromes[key] === state) {
            sourceTopChromes.remove(key)
            sourceTopChromeVersion += 1
        }
    }

    internal fun resolveSourceTopChrome(key: AlbumZoomTopChromeKey): AlbumZoomSourceTopChromeState? {
        // Read snapshot version so Layer D invalidates cleanly when a source top chrome attaches/disposes.
        @Suppress("UNUSED_VARIABLE")
        val version = sourceTopChromeVersion
        return sourceTopChromes[key]
    }

    /**
     * Draw-phase Snapshot-backed predicate: returns `true` iff [key]'s source top chrome should be
     * suppressed on Layer 0 and proxied into [AlbumZoomTransitionHost] Layer D (`zIndex = 1.8f`).
     * Short-circuits on [isActive] while idle so resting/scrolling Layer 0 never observes [progress].
     */
    internal fun shouldProxySourceTopChrome(key: AlbumZoomTopChromeKey): Boolean =
        isHostComposed &&
            isActive &&
            !isHandingOffToNavPush &&
            activeAnchor?.topChromeKey === key

    /** Draw-phase Snapshot-backed opacity for the proxied source top chrome in Layer D. */
    internal fun currentSourceTopChromeAlpha(): Float =
        computeZoomSourceTopChromeAlpha(
            phase = phase,
            progress = progress,
            settledHandoffLatched = settledHandoffLatched,
            isHandingOffToNavPush = isHandingOffToNavPush,
            isOffscreenDissolving = isOffscreenDissolving,
            dissolveAlpha = dissolveAlpha,
        )

    /** Snapshot-backed check for whether the user scrolled Layer 0 since the active zoom opened. */
    internal fun hasActiveSourceScrolled(): Boolean =
        hasSourceAnchorScrolled(
            initialBoundsInRoot = activeAnchor?.boundsInRoot,
            liveBoundsInRoot = liveActiveAnchorBoundsInRoot,
        )

    /**
     * Draw-phase Snapshot-backed gate telling a source screen's local top-bar `LiquidBackdrop`
     * to freeze its recorded `GraphicsLayer` while proxied and un-scrolled, so `hiddenSourceKey`
     * blanking the tapped card never mutates the live `RenderNode` behind `<`, `排序`, or `[☆|•••]`.
     */
    fun shouldFreezeSourceTopChromeBackdrop(key: AlbumZoomTopChromeKey): Boolean =
        shouldProxySourceTopChrome(key) && !hasActiveSourceScrolled()

    /**
     * Draw-phase Snapshot-backed gate deciding whether a source screen's local top-bar
     * `LiquidBackdrop` should patch the blanked source card slot with [activeCoverPainter] inside
     * its offscreen `GraphicsLayer` (never on the main screen) so floating glass controls keep
     * exact artwork refraction across Open Frame 0, Open/Close fades, and Close Landing.
     */
    fun shouldPatchSourceTopChromeBackdrop(key: AlbumZoomTopChromeKey): Boolean =
        shouldProxySourceTopChrome(key) &&
            hiddenSourceKey != null &&
            currentSourceTopChromeAlpha() > 0.001f

    /**
     * Draws [activeCoverPainter] with exact `ContentScale.Crop` & rounded corner clip directly
     * into the source screen's offscreen `LiquidBackdrop` `GraphicsLayer` at the live blanked card
     * slot rect (`resolvedAnchorBoundsInRoot - backdropOriginInRoot`).
     */
    fun drawPatchedSourceArtworkInBackdrop(
        key: AlbumZoomTopChromeKey,
        backdropOriginInRoot: Offset,
        drawScope: DrawScope,
    ) {
        if (!shouldPatchSourceTopChromeBackdrop(key)) return
        val anchor = activeAnchor ?: return
        val painter = activeCoverPainter ?: resolveSourceCoverPainter(anchor.sourceKey) ?: return
        val liveBounds = resolvedAnchorBoundsInRoot(anchor)
        if (liveBounds.isEmpty) return
        val left = liveBounds.left - backdropOriginInRoot.x
        val top = liveBounds.top - backdropOriginInRoot.y
        val right = liveBounds.right - backdropOriginInRoot.x
        val bottom = liveBounds.bottom - backdropOriginInRoot.y
        val dstW = right - left
        val dstH = bottom - top
        if (dstW <= 0.5f || dstH <= 0.5f) return
        if (bottom <= 0f || top >= drawScope.size.height || right <= 0f || left >= drawScope.size.width) {
            return
        }
        val cornerPx = with(drawScope) { anchor.cornerRadiusDp.coerceAtLeast(0f).dp.toPx() }
            .coerceIn(0f, minOf(dstW, dstH) * 0.5f)
        backdropPatchClipPath.reset()
        backdropPatchClipPath.addRoundRect(
            RoundRect(
                left = left,
                top = top,
                right = right,
                bottom = bottom,
                cornerRadius = CornerRadius(cornerPx, cornerPx),
            ),
        )
        val srcSize = painter.intrinsicSize
        val drawW: Float
        val drawH: Float
        if (srcSize.isSpecified && srcSize.width > 0f && srcSize.height > 0f) {
            val scale = maxOf(dstW / srcSize.width, dstH / srcSize.height)
            drawW = srcSize.width * scale
            drawH = srcSize.height * scale
        } else {
            drawW = dstW
            drawH = dstH
        }
        val dx = left + (dstW - drawW) * 0.5f
        val dy = top + (dstH - drawH) * 0.5f
        drawScope.clipPath(backdropPatchClipPath) {
            translate(left = dx, top = dy) {
                with(painter) {
                    draw(size = Size(drawW, drawH))
                }
            }
        }
    }

    internal fun setHeroArtworkComposed(composed: Boolean) {
        isHeroArtworkComposed = composed
    }

    internal fun onSourceArtworkComposed(sourceKey: String) {
        if (activeAnchor?.sourceKey == sourceKey) {
            isSourceArtworkComposed = true
        }
    }

    internal fun onSourceArtworkDisposed(sourceKey: String) {
        sourceCoverPainters.remove(sourceKey)
        val current = activeAnchor ?: return
        if (current.sourceKey != sourceKey) return
        isSourceArtworkComposed = false
        if (phase == JellyZoomPhase.CLOSING) {
            beginOffscreenDissolve()
        }
    }

    val progress: Float
        get() = if (activeAnimationEpoch == transitionEpoch) {
            progressAnim.value
        } else {
            pendingInitialProgress
        }

    val offsetPx: Offset
        get() = if (activeAnimationEpoch == transitionEpoch) {
            Offset(offsetXAnim.value, offsetYAnim.value)
        } else {
            pendingInitialOffset
        }

    val dissolveAlpha: Float
        get() = if (isOffscreenDissolving) dissolveAlphaAnim.value.coerceIn(0f, 1f) else 1f

    val isActive: Boolean by derivedStateOf {
        activeAlbum != null && activeAnchor != null
    }

    val isHandingOffToNavPush: Boolean by derivedStateOf {
        isActive && navPushHandoffTargetEntryId != null
    }

    /** True while Back should dismiss this zoomed album rather than popping the underlying nav stack. */
    val isBlockingBackNavigation: Boolean by derivedStateOf {
        isActive && phase != JellyZoomPhase.CLOSING && navPushHandoffTargetEntryId == null
    }

    /** True while the zoom card is flying or being dragged (gates heavy nested backdrop blurs). */
    val isTransitioning: Boolean by derivedStateOf {
        isActive &&
            navPushHandoffTargetEntryId == null &&
            (!settledHandoffLatched || phase != JellyZoomPhase.SETTLED)
    }

    /**
     * True during the early portion of `CLOSING` while `detailContentAlpha > 0f`. Once false,
     * the hosted `AlbumDetailScreen` unmounts cleanly with zero visual pop while the shared cover
     * finishes shrinking into its slot.
     */
    val isClosingDetailFadeActive: Boolean by derivedStateOf {
        isActive &&
            phase == JellyZoomPhase.CLOSING &&
            !isOffscreenDissolving &&
            JellyZoomTransitionMath.isClosingDetailContentVisible(
                rawProgress = progress,
                hasClosingOriginRect = closingOriginRect != null,
                closingFromScrolledHero = closingFromScrolledHero,
                closingFromMidOpen = closingFromMidOpen,
            )
    }

    /**
     * Closing overlay is non-blocking from Frame 0 so Layer 0 underneath stays immediately
     * scrollable and clickable before the shrink animation completes.
     */
    val shouldBlockUnderlyingTouchesWhileClosing: Boolean
        get() = false

    /**
     * Source card key whose artwork should stay hidden (`alpha = 0f`) while the zoom overlay owns
     * the shared album cover. Read inside `graphicsLayer` on source cards for 0 recompositions.
     */
    val hiddenSourceKey: String?
        get() = if (isActive && !isOffscreenDissolving && navPushHandoffTargetEntryId == null) {
            activeAnchor?.sourceKey
        } else {
            null
        }

    /**
     * Draw-phase atomic guard checked inside [AlbumZoomTransitionHost] `graphicsLayer` blocks so
     * clearing or superseding a session hides stale overlay layers in the exact same draw frame
     * that [hiddenSourceKey] releases the source card.
     */
    fun isSessionActive(sessionId: Long): Boolean =
        isActive && openSessionId == sessionId

    fun readNavPushProgress(): Float =
        if (isHandingOffToNavPush) {
            navPushProgressProvider?.invoke()?.coerceIn(0f, 1f) ?: 0f
        } else {
            0f
        }

    /** Returns the latest live unclipped root-space bounds for [anchor], falling back to its open-time snapshot. */
    fun resolvedAnchorBoundsInRoot(anchor: AlbumZoomAnchor): Rect =
        liveActiveAnchorBoundsInRoot?.takeIf { !it.isEmpty } ?: anchor.boundsInRoot

    /** Returns the latest live ancestor-clipped visible bounds for [anchor], if any. */
    fun resolvedAnchorVisibleBoundsInRoot(anchor: AlbumZoomAnchor): Rect? =
        liveActiveAnchorVisibleBoundsInRoot?.takeIf { !it.isEmpty }
            ?: anchor.visibleBoundsInRoot?.takeIf { !it.isEmpty }

    /**
     * Tracks live unclipped & visible root-space bounds reported by `Modifier.albumZoomSourceArtwork`
     * for the active album card so closing always converges seamlessly onto its live moving slot
     * even while the user scrolls Layer 0 underneath. If the card scrolls completely out of the
     * viewport during `CLOSING`, transitions smoothly into an off-edge dissolve instead of freezing
     * over a different card.
     */
    internal fun updateLiveSourceBounds(
        sourceKey: String,
        boundsInRoot: Rect,
        visibleBoundsInRoot: Rect? = null,
    ) {
        val current = activeAnchor ?: return
        if (current.sourceKey != sourceKey) return
        if (boundsInRoot.isEmpty || !boundsInRoot.left.isFinite() || !boundsInRoot.top.isFinite()) return

        val sanitizedVisible = visibleBoundsInRoot?.takeIf {
            !it.isEmpty && it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite()
        }
        val vw = hostViewportSize.width
        val vh = hostViewportSize.height
        val hasViewport = vw > 1f && vh > 1f
        val intersectsViewport = !hasViewport || (
            boundsInRoot.right > hostOriginInRoot.x + 1f &&
                boundsInRoot.left < hostOriginInRoot.x + vw - 1f &&
                boundsInRoot.bottom > hostOriginInRoot.y + 1f &&
                boundsInRoot.top < hostOriginInRoot.y + vh - 1f
            )

        if (phase == JellyZoomPhase.CLOSING) {
            val prev = liveActiveAnchorBoundsInRoot ?: current.boundsInRoot
            val prevVisible = liveActiveAnchorVisibleBoundsInRoot ?: current.visibleBoundsInRoot
            val effectiveVisible = if (intersectsViewport) sanitizedVisible else null
            if (rectMaxDelta(boundsInRoot, prev) >= 0.5f || optionalRectMaxDelta(effectiveVisible, prevVisible) >= 0.5f) {
                liveActiveAnchorBoundsInRoot = boundsInRoot
                liveActiveAnchorVisibleBoundsInRoot = effectiveVisible
            }
            if (!intersectsViewport) {
                beginOffscreenDissolve()
                return
            }
            if (isOffscreenDissolving) {
                // Source card scrolled back into viewport while dissolving -> hand off immediately
                // to the live visible card so duplicate covers never coexist.
                dismissImmediately()
            }
            return
        }

        val prev = liveActiveAnchorBoundsInRoot ?: current.boundsInRoot
        val prevVisible = liveActiveAnchorVisibleBoundsInRoot ?: current.visibleBoundsInRoot
        if (maxOf(rectMaxDelta(boundsInRoot, prev), optionalRectMaxDelta(sanitizedVisible, prevVisible)) < 0.75f) {
            return
        }
        if (intersectsViewport) {
            liveActiveAnchorBoundsInRoot = boundsInRoot
            liveActiveAnchorVisibleBoundsInRoot = sanitizedVisible
        }
    }

    fun open(
        album: Album,
        anchor: AlbumZoomAnchor,
    ) {
        if (anchor.boundsInRoot.isEmpty) return
        val currentP = progress.coerceIn(0f, 1f)
        val currentOff = offsetPx
        val detailStillMounted = isClosingDetailFadeActive
        val canReverseSameClosingAlbum = isActive &&
            phase == JellyZoomPhase.CLOSING &&
            !isOffscreenDissolving &&
            navPushHandoffTargetEntryId == null &&
            activeAlbum?.serverId == album.serverId &&
            activeAlbum?.id == album.id &&
            activeAnchor?.sourceKey == anchor.sourceKey &&
            !closingFromScrolledHero &&
            closingOriginRect == null &&
            abs(currentOff.x) < 1f &&
            abs(currentOff.y) < 1f &&
            currentP in 0.02f..0.98f

        val myEpoch = transitionEpoch + 1L
        transitionEpoch = myEpoch
        activeJob?.cancel()
        dragSnapJob?.cancel()
        dragSnapJob = null
        dissolveJob?.cancel()
        dissolveJob = null

        if (canReverseSameClosingAlbum) {
            if (!detailStillMounted) {
                openSessionId += 1L
                isHeroArtworkComposed = false
            }
            reversingFromTightClose = !closingFromMidOpen
            closingFromMidOpen = false
            closingFromScrolledHero = false
            closingOriginRect = null
            closingOriginCornerPx = null
            isOffscreenDissolving = false
            isSourceArtworkComposed = true
            liveActiveAnchorBoundsInRoot = null
            liveActiveAnchorVisibleBoundsInRoot = null
            activeAlbum = album
            activeAnchor = anchor
            pendingInitialProgress = currentP
            pendingInitialOffset = Offset.Zero
            settledHandoffLatched = false
            phase = JellyZoomPhase.OPENING

            activeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                progressAnim.snapTo(currentP)
                offsetXAnim.snapTo(0f)
                offsetYAnim.snapTo(0f)
                dissolveAlphaAnim.snapTo(1f)
                if (myEpoch != transitionEpoch) return@launch
                activeAnimationEpoch = myEpoch
                if (!detailStillMounted) {
                    awaitNextFrame()
                    if (myEpoch != transitionEpoch) return@launch
                }
                animateOpenToSettled(myEpoch)
            }
            return
        }

        openSessionId += 1L
        activeCoverPainter = null
        isHeroArtworkComposed = false
        isSourceArtworkComposed = true
        closingFromScrolledHero = false
        closingFromMidOpen = false
        reversingFromTightClose = false
        isOffscreenDissolving = false
        navPushHandoffTargetEntryId = null
        heroArtworkBoundsInRoot = null
        liveActiveAnchorBoundsInRoot = null
        liveActiveAnchorVisibleBoundsInRoot = null
        closingOriginRect = null
        closingOriginCornerPx = null
        pendingInitialProgress = 0f
        pendingInitialOffset = Offset.Zero
        activeAlbum = album
        activeAnchor = anchor
        settledHandoffLatched = false
        phase = JellyZoomPhase.OPENING

        activeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            progressAnim.snapTo(0f)
            offsetXAnim.snapTo(0f)
            offsetYAnim.snapTo(0f)
            dissolveAlphaAnim.snapTo(1f)
            if (myEpoch != transitionEpoch) return@launch
            activeAnimationEpoch = myEpoch
            // Let AlbumDetailScreen finish initial composition & layout offscreen on Frame 0
            // before starting the 120Hz zoom spring so Frame 0 never stutters.
            awaitNextFrame()
            if (myEpoch != transitionEpoch) return@launch
            animateOpenToSettled(myEpoch)
        }
    }

    private suspend fun animateOpenToSettled(myEpoch: Long) {
        val spec = JellyZoomTransitionMath.OpenProfile.toSpringSpec(timeScale)
        coroutineScope {
            if (abs(offsetXAnim.value) > 0.01f) {
                launch { offsetXAnim.animateTo(0f, animationSpec = spec) }
            }
            if (abs(offsetYAnim.value) > 0.01f) {
                launch { offsetYAnim.animateTo(0f, animationSpec = spec) }
            }
            launch {
                progressAnim.animateTo(
                    targetValue = 1f,
                    animationSpec = spec,
                ) {
                    if (
                        myEpoch == transitionEpoch &&
                        value >= JellyZoomTransitionMath.SETTLED_HANDOFF_PROGRESS &&
                        abs(velocity) <= 0.45f &&
                        abs(offsetXAnim.value) <= 1f &&
                        abs(offsetYAnim.value) <= 1f
                    ) {
                        settledHandoffLatched = true
                    }
                }
            }
        }
        if (myEpoch == transitionEpoch) {
            pendingInitialProgress = 1f
            pendingInitialOffset = Offset.Zero
            closingOriginRect = null
            closingOriginCornerPx = null
            progressAnim.snapTo(1f)
            offsetXAnim.snapTo(0f)
            offsetYAnim.snapTo(0f)
            dissolveAlphaAnim.snapTo(1f)
            reversingFromTightClose = false
            settledHandoffLatched = true
            phase = JellyZoomPhase.SETTLED
        }
    }

    /**
     * Normal zoom collapse triggered by top-left `<` back button or system edge-swipe back.
     */
    fun dismissWithSpring() {
        if (!isActive) return
        if (phase == JellyZoomPhase.CLOSING || navPushHandoffTargetEntryId != null) return
        val currentP = progress.coerceIn(0f, 1f)
        val currentOff = offsetPx
        val wasOpening = phase == JellyZoomPhase.OPENING
        val wasReversingTight = reversingFromTightClose

        val myEpoch = transitionEpoch + 1L
        transitionEpoch = myEpoch
        activeJob?.cancel()
        dragSnapJob?.cancel()
        dragSnapJob = null
        dissolveJob?.cancel()
        dissolveJob = null
        closingFromMidOpen = wasOpening && !wasReversingTight && currentP < 0.99f
        reversingFromTightClose = false
        closingFromScrolledHero = if (wasOpening) {
            false
        } else {
            shouldUseScrolledHeroClose(
                phase = phase,
                isHeroArtworkComposed = isHeroArtworkComposed,
                heroArtworkBounds = heroArtworkBoundsInRoot,
                viewportHeightPx = hostViewportSize.height,
                visibleTopBoundaryPx = heroVisibleTopBoundaryPx,
            )
        }
        closingOriginRect = null
        closingOriginCornerPx = null
        isOffscreenDissolving = false
        pendingInitialProgress = currentP
        pendingInitialOffset = currentOff
        settledHandoffLatched = false
        phase = JellyZoomPhase.CLOSING

        activeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            progressAnim.snapTo(currentP)
            offsetXAnim.snapTo(currentOff.x)
            offsetYAnim.snapTo(currentOff.y)
            dissolveAlphaAnim.snapTo(1f)
            if (myEpoch != transitionEpoch) return@launch
            activeAnimationEpoch = myEpoch
            if (!isSourceArtworkComposed) {
                beginOffscreenDissolve()
            }
            runClosingSpringsWithEarlySettle(
                myEpoch = myEpoch,
                initialVelocity = Offset.Zero,
            )
        }
    }

    fun canBeginCoverDrag(): Boolean =
        isActive &&
            phase != JellyZoomPhase.CLOSING &&
            navPushHandoffTargetEntryId == null &&
            (phase != JellyZoomPhase.OPENING || progress >= MIN_OPENING_DRAG_TAKEOVER_PROGRESS)

    fun beginCoverDrag(): Boolean {
        if (!canBeginCoverDrag()) return false
        val currentP = progress.coerceIn(0f, 1f)
        val currentOff = offsetPx
        val myEpoch = transitionEpoch + 1L
        transitionEpoch = myEpoch
        activeJob?.cancel()
        activeJob = null
        dragSnapJob?.cancel()
        dragSnapJob = null
        dissolveJob?.cancel()
        dissolveJob = null
        closingFromScrolledHero = false
        closingFromMidOpen = false
        reversingFromTightClose = false
        isOffscreenDissolving = false
        closingOriginRect = null
        closingOriginCornerPx = null
        pendingInitialProgress = currentP
        pendingInitialOffset = currentOff
        settledHandoffLatched = false
        phase = JellyZoomPhase.DRAGGING
        dragSnapJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (myEpoch != transitionEpoch || phase != JellyZoomPhase.DRAGGING) return@launch
            progressAnim.snapTo(currentP)
            if (myEpoch != transitionEpoch || phase != JellyZoomPhase.DRAGGING) return@launch
            offsetXAnim.snapTo(currentOff.x)
            offsetYAnim.snapTo(currentOff.y)
            dissolveAlphaAnim.snapTo(1f)
            if (myEpoch == transitionEpoch && phase == JellyZoomPhase.DRAGGING) {
                activeAnimationEpoch = myEpoch
            }
        }
        return true
    }

    fun updateCoverDrag(
        totalDragDeltaPx: Offset,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
    ) {
        if (!isActive || phase != JellyZoomPhase.DRAGGING) return
        val myEpoch = transitionEpoch
        val drag = JellyZoomTransitionMath.computeInteractiveDrag(
            dragDeltaPx = totalDragDeltaPx,
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = viewportHeightPx,
        )
        pendingInitialProgress = drag.progress
        pendingInitialOffset = drag.offsetPx
        dragSnapJob?.cancel()
        dragSnapJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (myEpoch != transitionEpoch || phase != JellyZoomPhase.DRAGGING) return@launch
            progressAnim.snapTo(drag.progress)
            if (myEpoch != transitionEpoch || phase != JellyZoomPhase.DRAGGING) return@launch
            offsetXAnim.snapTo(drag.offsetPx.x)
            offsetYAnim.snapTo(drag.offsetPx.y)
            if (myEpoch == transitionEpoch && phase == JellyZoomPhase.DRAGGING) {
                activeAnimationEpoch = myEpoch
            }
        }
    }

    fun endCoverDrag(
        totalDragDeltaPx: Offset,
        velocityPxPerSec: Offset,
        densityPxPerDp: Float,
    ) {
        if (!isActive || phase != JellyZoomPhase.DRAGGING || navPushHandoffTargetEntryId != null) return
        val currentP = progress.coerceIn(0f, 1f)
        val currentOffset = offsetPx
        val myEpoch = transitionEpoch + 1L
        transitionEpoch = myEpoch
        activeJob?.cancel()
        dragSnapJob?.cancel()
        dragSnapJob = null
        dissolveJob?.cancel()
        dissolveJob = null

        val shouldDismiss = JellyZoomTransitionMath.shouldCommitDismiss(
            dragDeltaPx = totalDragDeltaPx,
            velocityPxPerSec = velocityPxPerSec,
            densityPxPerDp = densityPxPerDp,
        )
        if (shouldDismiss) {
            val anchor = activeAnchor
            val fullW = hostViewportSize.width.coerceAtLeast(1f)
            val fullH = hostViewportSize.height.coerceAtLeast(1f)
            val dp = densityPxPerDp.coerceAtLeast(1f)
            val clampedVel = JellyZoomTransitionMath.clampFlingVelocity(
                velocityPxPerSec = velocityPxPerSec,
                densityPxPerDp = densityPxPerDp,
            )

            // Snapshot the exact live DRAGGING container rect & corner radius so switching from
            // DRAGGING -> CLOSING has 0.000px position/size jump and 100% C1 velocity continuity.
            val sourceInHost = anchor?.let {
                val liveBounds = resolvedAnchorBoundsInRoot(it)
                Rect(
                    left = liveBounds.left - hostOriginInRoot.x,
                    top = liveBounds.top - hostOriginInRoot.y,
                    right = liveBounds.right - hostOriginInRoot.x,
                    bottom = liveBounds.bottom - hostOriginInRoot.y,
                )
            }
            val startOffsetX: Float
            val startOffsetY: Float
            if (anchor != null && sourceInHost != null && hostViewportSize.width > 1f && hostViewportSize.height > 1f) {
                val fullRect = Rect(0f, 0f, fullW, fullH)
                val heroRect = heroArtworkBoundsInRoot?.takeIf { !it.isEmpty } ?: fullRect
                val releaseFrame = JellyZoomTransitionMath.computeFrame(
                    rawProgress = currentP,
                    offsetPx = currentOffset,
                    phase = JellyZoomPhase.DRAGGING,
                    sourceArtworkRect = sourceInHost,
                    fullViewportRect = fullRect,
                    targetHeroArtworkRect = heroRect,
                    sourceCornerDp = anchor.cornerRadiusDp,
                    screenCornerRadiusPx = screenCornerRadiusPx.takeIf { it > 0f } ?: (36f * dp),
                    densityPxPerDp = dp,
                    settledHandoffLatched = false,
                )
                closingOriginRect = releaseFrame.containerRect
                closingOriginCornerPx = releaseFrame.containerCornerRadiusPx
                startOffsetX = releaseFrame.containerRect.center.x - sourceInHost.center.x
                startOffsetY = releaseFrame.containerRect.center.y - sourceInHost.center.y
            } else {
                closingOriginRect = null
                closingOriginCornerPx = null
                startOffsetX = currentOffset.x
                startOffsetY = currentOffset.y
            }

            val startProgress = if (closingOriginRect != null) 1f else currentP
            val startOffset = Offset(startOffsetX, startOffsetY)
            closingFromScrolledHero = false
            closingFromMidOpen = false
            reversingFromTightClose = false
            isOffscreenDissolving = false
            pendingInitialProgress = startProgress
            pendingInitialOffset = startOffset
            settledHandoffLatched = false
            phase = JellyZoomPhase.CLOSING
            activeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                progressAnim.snapTo(startProgress)
                offsetXAnim.snapTo(startOffset.x)
                offsetYAnim.snapTo(startOffset.y)
                dissolveAlphaAnim.snapTo(1f)
                if (myEpoch != transitionEpoch) return@launch
                activeAnimationEpoch = myEpoch
                if (!isSourceArtworkComposed) {
                    beginOffscreenDissolve()
                }
                runClosingSpringsWithEarlySettle(
                    myEpoch = myEpoch,
                    initialVelocity = clampedVel,
                )
            }
        } else {
            // Stay in drag-geometry CANCELING phase so releasing a short drag never pops size/position.
            closingOriginRect = null
            closingOriginCornerPx = null
            reversingFromTightClose = false
            isOffscreenDissolving = false
            pendingInitialProgress = currentP
            pendingInitialOffset = currentOffset
            phase = JellyZoomPhase.CANCELING
            activeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                progressAnim.snapTo(currentP)
                offsetXAnim.snapTo(currentOffset.x)
                offsetYAnim.snapTo(currentOffset.y)
                dissolveAlphaAnim.snapTo(1f)
                if (myEpoch != transitionEpoch) return@launch
                activeAnimationEpoch = myEpoch
                val cancelSpec = JellyZoomTransitionMath.CancelReturnProfile.toSpringSpec(timeScale)
                coroutineScope {
                    launch { progressAnim.animateTo(1f, animationSpec = cancelSpec) }
                    launch { offsetXAnim.animateTo(0f, animationSpec = cancelSpec) }
                    launch { offsetYAnim.animateTo(0f, animationSpec = cancelSpec) }
                }
                if (myEpoch == transitionEpoch) {
                    pendingInitialProgress = 1f
                    pendingInitialOffset = Offset.Zero
                    closingOriginRect = null
                    closingOriginCornerPx = null
                    progressAnim.snapTo(1f)
                    offsetXAnim.snapTo(0f)
                    offsetYAnim.snapTo(0f)
                    dissolveAlphaAnim.snapTo(1f)
                    settledHandoffLatched = true
                    phase = JellyZoomPhase.SETTLED
                }
            }
        }
    }

    /**
     * Keeps the live settled zoomed `AlbumDetailScreen` mounted as the outgoing parallax sheet
     * (`translationX = 0% -> -24%` + dim scrim) while `IosParallaxNavHost` slides a pushed route
     * (such as `ArtistDetail`) directly over it with zero flash back to the previous page.
     */
    fun beginNavPushHandoff(targetEntryId: Long) {
        if (!isActive) return
        val myEpoch = transitionEpoch + 1L
        transitionEpoch = myEpoch
        activeJob?.cancel()
        activeJob = null
        dragSnapJob?.cancel()
        dragSnapJob = null
        dissolveJob?.cancel()
        dissolveJob = null
        closingFromScrolledHero = false
        closingFromMidOpen = false
        reversingFromTightClose = false
        isOffscreenDissolving = false
        closingOriginRect = null
        closingOriginCornerPx = null
        pendingInitialProgress = 1f
        pendingInitialOffset = Offset.Zero
        settledHandoffLatched = true
        phase = JellyZoomPhase.SETTLED
        navPushHandoffTargetEntryId = targetEntryId
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            progressAnim.snapTo(1f)
            offsetXAnim.snapTo(0f)
            offsetYAnim.snapTo(0f)
            dissolveAlphaAnim.snapTo(1f)
            if (myEpoch == transitionEpoch) {
                activeAnimationEpoch = myEpoch
            }
        }
    }

    /**
     * Completes an active parallax push handoff once the incoming route has covered the screen
     * (or if the push was interrupted by another navigation).
     */
    fun completeNavPushHandoff(targetEntryId: Long? = null) {
        val currentTarget = navPushHandoffTargetEntryId ?: return
        if (targetEntryId != null && currentTarget != targetEntryId) return
        dismissImmediately()
    }

    /**
     * Immediately clears the zoom overlay (e.g., tab switch, server switch, or route change).
     */
    fun dismissImmediately() {
        val myEpoch = transitionEpoch + 1L
        transitionEpoch = myEpoch
        activeJob?.cancel()
        activeJob = null
        dragSnapJob?.cancel()
        dragSnapJob = null
        dissolveJob?.cancel()
        dissolveJob = null
        pendingInitialProgress = 0f
        pendingInitialOffset = Offset.Zero
        clearState()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            progressAnim.snapTo(0f)
            offsetXAnim.snapTo(0f)
            offsetYAnim.snapTo(0f)
            dissolveAlphaAnim.snapTo(1f)
            if (myEpoch == transitionEpoch) {
                activeAnimationEpoch = myEpoch
            }
        }
    }

    private fun beginOffscreenDissolve() {
        if (!isActive || phase != JellyZoomPhase.CLOSING || isOffscreenDissolving) return
        val currentP = progress.coerceIn(0f, 1f)
        val currentOff = offsetPx
        if (currentP <= 0.02f && hypot(currentOff.x, currentOff.y) <= 4f) {
            dismissImmediately()
            return
        }
        val myEpoch = transitionEpoch
        isOffscreenDissolving = true
        dissolveJob?.cancel()
        dissolveJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            dissolveAlphaAnim.snapTo(1f)
            val safeScale = if (timeScale.isFinite()) timeScale.coerceAtLeast(0.1f) else 1f
            val durationMs = (OFFSCREEN_DISSOLVE_DURATION_MS / safeScale).toInt().coerceIn(60, 420)
            dissolveAlphaAnim.animateTo(
                targetValue = 0f,
                animationSpec = tween(
                    durationMillis = durationMs,
                    easing = FastOutSlowInEasing,
                ),
            )
            if (myEpoch == transitionEpoch) {
                dismissImmediately()
            }
        }
    }

    private suspend fun runClosingSpringsWithEarlySettle(
        myEpoch: Long,
        initialVelocity: Offset,
    ) {
        val closeSpec = JellyZoomTransitionMath.CloseProfile.toSpringSpec(timeScale)
        val offsetSpec = JellyZoomTransitionMath.FlingReturnOffsetProfile.toSpringSpec(timeScale)
        var settledEarly = false

        coroutineScope {
            val closeGroupJob = launch {
                fun checkEarlySettle() {
                    if (
                        !settledEarly &&
                        myEpoch == transitionEpoch &&
                        JellyZoomTransitionMath.isCloseVisuallySettled(
                            rawProgress = progressAnim.value,
                            offsetPx = Offset(offsetXAnim.value, offsetYAnim.value),
                        )
                    ) {
                        settledEarly = true
                        clearState()
                        this@launch.cancel()
                    }
                }

                launch {
                    progressAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = closeSpec,
                    ) {
                        checkEarlySettle()
                    }
                }
                launch {
                    offsetXAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = offsetSpec,
                        initialVelocity = initialVelocity.x,
                    ) {
                        checkEarlySettle()
                    }
                }
                launch {
                    offsetYAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = offsetSpec,
                        initialVelocity = initialVelocity.y,
                    ) {
                        checkEarlySettle()
                    }
                }
            }
            closeGroupJob.join()
        }

        if (myEpoch == transitionEpoch) {
            dissolveJob?.cancel()
            dissolveJob = null
            if (!settledEarly) {
                clearState()
            }
            pendingInitialProgress = 0f
            pendingInitialOffset = Offset.Zero
            progressAnim.snapTo(0f)
            offsetXAnim.snapTo(0f)
            offsetYAnim.snapTo(0f)
            dissolveAlphaAnim.snapTo(1f)
            activeAnimationEpoch = myEpoch
        }
    }

    private fun clearState() {
        activeAlbum = null
        activeAnchor = null
        activeCoverPainter = null
        liveActiveAnchorBoundsInRoot = null
        liveActiveAnchorVisibleBoundsInRoot = null
        heroArtworkBoundsInRoot = null
        isHeroArtworkComposed = false
        isSourceArtworkComposed = true
        closingFromScrolledHero = false
        closingFromMidOpen = false
        reversingFromTightClose = false
        isOffscreenDissolving = false
        closingOriginRect = null
        closingOriginCornerPx = null
        navPushHandoffTargetEntryId = null
        settledHandoffLatched = false
        phase = JellyZoomPhase.SETTLED
    }

    companion object {
        internal const val OFFSCREEN_DISSOLVE_DURATION_MS: Float = 95f
        internal const val MIN_OPENING_DRAG_TAKEOVER_PROGRESS: Float = 0.35f
    }
}

@Composable
fun rememberAlbumZoomController(): AlbumZoomController {
    val scope = rememberCoroutineScope()
    val timeScale = LocalJellyTimeScale.current
    return remember(scope) {
        AlbumZoomController(
            scope = scope,
            timeScale = timeScale,
        )
    }.also {
        it.timeScale = timeScale
    }
}

/**
 * Tracks a Home / Library / Artist album card's root-space coordinates passively in [boundsRef]
 * via a zero-`composed {}` [Modifier.Node] (`LayoutAwareModifierNode` + `DrawModifierNode`) and
 * suppresses ONLY the source card's draw while [LocalAlbumZoomController] owns the shared zoom
 * transition for [sourceKey] — eliminating per-card `composed {}`, `DisposableEffect`,
 * `onGloballyPositioned`, and idle `graphicsLayer` allocations during 120Hz scrolling.
 */
fun Modifier.albumZoomSourceArtwork(
    sourceKey: String,
    boundsRef: AlbumTileBoundsRef,
): Modifier = this then AlbumZoomSourceArtworkElement(
    sourceKey = sourceKey,
    boundsRef = boundsRef,
)

private data class AlbumZoomSourceArtworkElement(
    val sourceKey: String,
    val boundsRef: AlbumTileBoundsRef,
) : ModifierNodeElement<AlbumZoomSourceArtworkNode>() {
    override fun create(): AlbumZoomSourceArtworkNode = AlbumZoomSourceArtworkNode(
        sourceKey = sourceKey,
        boundsRef = boundsRef,
    )

    override fun update(node: AlbumZoomSourceArtworkNode) {
        node.update(sourceKey = sourceKey, boundsRef = boundsRef)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "albumZoomSourceArtwork"
        properties["sourceKey"] = sourceKey
    }
}

private class AlbumZoomSourceArtworkNode(
    private var sourceKey: String,
    private var boundsRef: AlbumTileBoundsRef,
) : Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    LayoutAwareModifierNode,
    DrawModifierNode {

    private var registeredKey: String? = null
    private var registeredController: AlbumZoomController? = null

    override fun onAttach() {
        syncBinding()
    }

    override fun onDetach() {
        boundsRef.coordinates = null
        boundsRef.topChromeKey = null
        registeredKey?.let { key ->
            registeredController?.onSourceArtworkDisposed(key)
        }
        registeredKey = null
        registeredController = null
    }

    fun update(sourceKey: String, boundsRef: AlbumTileBoundsRef) {
        val oldBoundsRef = this.boundsRef
        this.sourceKey = sourceKey
        this.boundsRef = boundsRef
        if (oldBoundsRef !== boundsRef) {
            oldBoundsRef.coordinates = null
            oldBoundsRef.topChromeKey = null
        }
        if (isAttached) {
            syncBinding()
        }
    }

    private fun syncBinding(): AlbumZoomController? {
        val controller = currentValueOf(LocalAlbumZoomController)
        boundsRef.topOcclusionPxProvider = currentValueOf(LocalAlbumZoomTopOcclusionPx)
        boundsRef.topChromeKey = currentValueOf(LocalAlbumZoomTopChromeKey)
        if (registeredKey != sourceKey || registeredController !== controller) {
            registeredKey?.let { oldKey ->
                registeredController?.onSourceArtworkDisposed(oldKey)
            }
            registeredKey = sourceKey
            registeredController = controller
            controller?.onSourceArtworkComposed(sourceKey)
        }
        return controller
    }

    private fun updateLiveZoomBoundsIfActive(
        controller: AlbumZoomController?,
        coordinates: LayoutCoordinates?,
    ) {
        if (controller == null || !controller.isActive) return
        if (controller.activeAnchor?.sourceKey != sourceKey) return
        val coords = coordinates?.takeIf { it.isAttached } ?: return
        val unclipped = coords.unclippedBoundsInRoot()
        val rawVisible = coords.boundsInRoot().takeIf { !it.isEmpty }
        if (!unclipped.isEmpty) {
            val effectiveVisible = applyTopOcclusionToVisibleRect(
                unclippedBoundsInRoot = unclipped,
                visibleBoundsInRoot = rawVisible,
                topOcclusionBottomPx = boundsRef.topOcclusionPxProvider?.invoke() ?: 0f,
            )
            boundsRef.boundsInRoot = unclipped
            boundsRef.rawVisibleBoundsInRoot = rawVisible
            boundsRef.visibleBoundsInRoot = effectiveVisible
            controller.updateLiveSourceBounds(
                sourceKey = sourceKey,
                boundsInRoot = unclipped,
                visibleBoundsInRoot = effectiveVisible,
            )
        }
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        boundsRef.coordinates = coordinates
        val controller = syncBinding()
        updateLiveZoomBoundsIfActive(controller, coordinates)
    }

    override fun ContentDrawScope.draw() {
        val controller = registeredController ?: currentValueOf(LocalAlbumZoomController)
        if (controller != null && controller.isActive) {
            updateLiveZoomBoundsIfActive(controller, boundsRef.coordinates)
        }
        if (controller?.hiddenSourceKey != sourceKey) {
            drawContent()
        }
    }
}

/**
 * Wraps a browse screen's floating top chrome (`AmTopProgressiveScrim` plus floating `<` / inline
 * title / `排序` / `[ ☆ | ••• ]` / server pill / avatar controls) so that:
 * - While idle or scrolling (`shouldProxySourceTopChrome == false`), records into a hardware
 *   [GraphicsLayer] (`drawContent()` runs once) and immediately blits it via `drawLayer` so a
 *   pristine, artwork-refracted snapshot is ALREADY warm before any tap (0-frame Open blackout).
 * - While an album zoom launched from this screen is active (`shouldProxySourceTopChrome == true`),
 *   suppresses drawing on Layer 0 (`0x + 1x = 1.0x`, zero double-blend) and freezes the pristine
 *   snapshot so `hiddenSourceKey` blanking the tapped card never snaps Liquid Glass buttons white
 *   before Close Landing — re-recording only if cold, resized, or if the user actively scrolls
 *   Layer 0 underneath during interruptible `CLOSING`.
 */
fun Modifier.albumZoomSourceTopChrome(
    key: AlbumZoomTopChromeKey,
): Modifier = composed {
    val zoomController = LocalAlbumZoomController.current ?: return@composed this
    val chromeLayer = rememberGraphicsLayer()
    val chromeState = remember(chromeLayer) { AlbumZoomSourceTopChromeState(chromeLayer) }
    DisposableEffect(zoomController, key, chromeState) {
        zoomController.registerSourceTopChrome(key, chromeState)
        onDispose {
            chromeState.hasRecorded = false
            chromeState.recordedSize = IntSize.Zero
            zoomController.unregisterSourceTopChrome(key, chromeState)
        }
    }
    this
        .onGloballyPositioned { coords ->
            if (coords.isAttached) {
                val pos = coords.positionInRoot()
                if (pos.x.isFinite() && pos.y.isFinite() && chromeState.originInRoot != pos) {
                    chromeState.originInRoot = pos
                }
            }
        }
        .drawWithCache {
            val widthPx = size.width.roundToInt()
            val heightPx = size.height.roundToInt()
            val currentSize = IntSize(widthPx, heightPx)
            onDrawWithContent {
                if (!zoomController.shouldProxySourceTopChrome(key)) {
                    if (widthPx > 0 && heightPx > 0) {
                        chromeLayer.record(size = currentSize) {
                            this@onDrawWithContent.drawContent()
                        }
                        chromeState.recordedSize = currentSize
                        if (!chromeState.hasRecorded) {
                            chromeState.hasRecorded = true
                        }
                        drawLayer(chromeLayer)
                    } else {
                        drawContent()
                    }
                    return@onDrawWithContent
                }
                val proxyAlpha = zoomController.currentSourceTopChromeAlpha()
                if (
                    proxyAlpha > 0.001f &&
                    shouldReRecordProxiedTopChrome(
                        hasRecorded = chromeState.hasRecorded,
                        recordedSize = chromeState.recordedSize,
                        currentSize = currentSize,
                        hasScrolledSource = zoomController.hasActiveSourceScrolled(),
                    )
                ) {
                    chromeLayer.record(size = currentSize) {
                        this@onDrawWithContent.drawContent()
                    }
                    chromeState.recordedSize = currentSize
                    if (!chromeState.hasRecorded) {
                        chromeState.hasRecorded = true
                    }
                }
            }
        }
}
