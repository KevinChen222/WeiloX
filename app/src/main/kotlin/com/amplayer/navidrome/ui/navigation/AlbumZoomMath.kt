package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.jelly.JellyPhysics
import com.amplayer.navidrome.core.jelly.JellyZoomFrame
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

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

internal const val ALBUM_ZOOM_UNDERLAY_MAX_BLUR_DP: Float = 7f
internal const val ALBUM_ZOOM_UNDERLAY_MIN_SCALE: Float = 0.955f

/**
 * Unified `0 -> 7.dp` underlay blur for the Layer-0 browse stage beneath an active [AlbumZoom]:
 * ramps with flight [progress] and simultaneously dissolves with [dissolveAlpha] so the blur
 * never pops when a flight is torn down. Inactive, nav-push handoff, reduce-motion, and settled
 * states stay strictly at `0f`.
 */
internal fun computeAlbumZoomUnderlayBlurDp(
    isActive: Boolean,
    phase: JellyZoomPhase,
    isHandingOffToNavPush: Boolean,
    progress: Float,
    dissolveAlpha: Float,
    reduceMotion: Boolean,
    retiringUnderlayFactor: Float = 0f,
): Float {
    val activeFactor = if (!isActive || isHandingOffToNavPush || reduceMotion || phase == JellyZoomPhase.SETTLED) {
        0f
    } else {
        val safeProgress = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        val safeDissolve = if (dissolveAlpha.isFinite()) dissolveAlpha.coerceIn(0f, 1f) else 0f
        (safeProgress * safeDissolve).coerceIn(0f, 1f)
    }
    val retiringFactor = if (isHandingOffToNavPush || reduceMotion || !retiringUnderlayFactor.isFinite()) {
        0f
    } else {
        retiringUnderlayFactor.coerceIn(0f, 1f)
    }
    val effectiveFactor = maxOf(activeFactor, retiringFactor)
    return (ALBUM_ZOOM_UNDERLAY_MAX_BLUR_DP * effectiveFactor)
        .coerceIn(0f, ALBUM_ZOOM_UNDERLAY_MAX_BLUR_DP)
}

/**
 * Unified `1.0f -> 0.955f` "press down" depth scale for the Layer-0 browse stage beneath an active
 * [AlbumZoom]: ramps with flight [progress] and simultaneously dissolves with [dissolveAlpha] so the
 * scale never pops when a flight is torn down. Inactive, nav-push handoff, reduce-motion, and
 * settled states stay strictly at `1f`.
 */
internal fun computeAlbumZoomUnderlayScale(
    isActive: Boolean,
    phase: JellyZoomPhase,
    isHandingOffToNavPush: Boolean,
    progress: Float,
    dissolveAlpha: Float,
    reduceMotion: Boolean,
    retiringUnderlayFactor: Float = 0f,
): Float {
    val activeFactor = if (!isActive || isHandingOffToNavPush || reduceMotion || phase == JellyZoomPhase.SETTLED) {
        0f
    } else {
        val safeProgress = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        val safeDissolve = if (dissolveAlpha.isFinite()) dissolveAlpha.coerceIn(0f, 1f) else 0f
        (safeProgress * safeDissolve).coerceIn(0f, 1f)
    }
    val retiringFactor = if (isHandingOffToNavPush || reduceMotion || !retiringUnderlayFactor.isFinite()) {
        0f
    } else {
        retiringUnderlayFactor.coerceIn(0f, 1f)
    }
    val effectiveFactor = maxOf(activeFactor, retiringFactor)
    return lerp(1f, ALBUM_ZOOM_UNDERLAY_MIN_SCALE, effectiveFactor)
}

/**
 * Exact inverse of a [scale] applied around [pivot] to [rect], recovering the resting (unscaled)
 * root-space geometry so live source bounds stay pixel-accurate while Layer 0 is depth-scaled.
 */
internal fun unscaleRectAroundPivot(rect: Rect, pivot: Offset, scale: Float): Rect {
    if (
        rect.isEmpty ||
        !scale.isFinite() ||
        scale <= 0.1f ||
        abs(scale - 1f) < 1e-4f ||
        !pivot.x.isFinite() ||
        !pivot.y.isFinite()
    ) {
        return rect
    }
    val inv = 1f / scale
    return Rect(
        left = pivot.x + (rect.left - pivot.x) * inv,
        top = pivot.y + (rect.top - pivot.y) * inv,
        right = pivot.x + (rect.right - pivot.x) * inv,
        bottom = pivot.y + (rect.bottom - pivot.y) * inv,
    )
}

/**
 * Exact inverse of a [scale] applied around [pivot] to a point, recovering resting root-space
 * coordinates while Layer 0 is depth-scaled.
 */
internal fun unscalePointAroundPivot(point: Offset, pivot: Offset, scale: Float): Offset {
    if (
        !scale.isFinite() ||
        scale <= 0.05f ||
        abs(scale - 1f) < 1e-4f ||
        !point.x.isFinite() ||
        !point.y.isFinite() ||
        !pivot.x.isFinite() ||
        !pivot.y.isFinite()
    ) {
        return point
    }
    return Offset(
        x = pivot.x + (point.x - pivot.x) / scale,
        y = pivot.y + (point.y - pivot.y) / scale,
    )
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
 * re-record vs stay frozen:
 * - Returns `false` if no valid viewport size is measured yet.
 * - Returns `true` if no snapshot exists yet or viewport size changed.
 * - Returns `true` when actively transitioning (`OPENING`/`CLOSING` while `proxyAlpha > 0.001f`)
 *   so `AmTopProgressiveScrim` reflects the moving flying cover instead of pre-loading/freezing
 *   the resting cover blur, or when the user actively scrolls Layer 0 underneath.
 */
internal fun shouldReRecordProxiedTopChrome(
    hasRecorded: Boolean,
    recordedSize: IntSize,
    currentSize: IntSize,
    hasScrolledSource: Boolean,
    isTransitioning: Boolean = false,
    isBackdropFrozen: Boolean = false,
): Boolean {
    if (currentSize.width <= 0 || currentSize.height <= 0) return false
    if (!hasRecorded || recordedSize != currentSize || hasScrolledSource) return true
    return isTransitioning && !isBackdropFrozen
}

/**
 * Computed backdrop-space geometry & opacity for patching the live flying album artwork inside
 * a source screen's offscreen top-bar `LiquidBackdrop` recording pass.
 */
@Immutable
internal data class BackdropPatchPlacement(
    val artworkBoundsInBackdrop: Rect,
    val cornerDp: Float,
    val alpha: Float,
    val viewportClipInBackdrop: Rect?,
)

/**
 * Converts the active zoom [frame]'s live flying `artworkRect` (and optional `viewportClipRect`)
 * from [AlbumZoomTransitionHost]-local coordinates into the source `LiquidBackdrop`'s draw-scope
 * coordinates, returning `null` if hidden or completely outside [backdropSize] / viewport clip.
 */
internal fun resolveBackdropPatchPlacement(
    frame: JellyZoomFrame,
    hostOriginInRoot: Offset,
    backdropOriginInRoot: Offset,
    backdropSize: Size,
    dissolveAlpha: Float,
): BackdropPatchPlacement? {
    if (!frame.isSharedArtworkVisible) return null
    val safeDissolve = if (dissolveAlpha.isFinite()) dissolveAlpha.coerceIn(0f, 1f) else 1f
    val safeSharedAlpha = if (frame.sharedArtworkAlpha.isFinite()) {
        frame.sharedArtworkAlpha.coerceIn(0f, 1f)
    } else {
        0f
    }
    val effectiveAlpha = (safeSharedAlpha * safeDissolve).coerceIn(0f, 1f)
    if (effectiveAlpha <= 0.001f) return null

    val hostToBackdropDx = hostOriginInRoot.x - backdropOriginInRoot.x
    val hostToBackdropDy = hostOriginInRoot.y - backdropOriginInRoot.y
    val artwork = frame.artworkRect
    val left = artwork.left + hostToBackdropDx
    val top = artwork.top + hostToBackdropDy
    val right = artwork.right + hostToBackdropDx
    val bottom = artwork.bottom + hostToBackdropDy
    val width = right - left
    val height = bottom - top
    if (!width.isFinite() || !height.isFinite() || width <= 0.5f || height <= 0.5f) return null
    if (!backdropSize.width.isFinite() || !backdropSize.height.isFinite()) return null
    if (bottom <= 0f || top >= backdropSize.height || right <= 0f || left >= backdropSize.width) {
        return null
    }

    val clipInBackdrop = frame.viewportClipRect?.let { clip ->
        val clipLeft = clip.left + hostToBackdropDx
        val clipTop = clip.top + hostToBackdropDy
        val clipRight = clip.right + hostToBackdropDx
        val clipBottom = clip.bottom + hostToBackdropDy
        if (
            !clipLeft.isFinite() || !clipTop.isFinite() ||
            !clipRight.isFinite() || !clipBottom.isFinite() ||
            clipRight <= clipLeft + 0.5f ||
            clipBottom <= clipTop + 0.5f ||
            bottom <= clipTop ||
            top >= clipBottom ||
            right <= clipLeft ||
            left >= clipRight
        ) {
            return null
        }
        Rect(left = clipLeft, top = clipTop, right = clipRight, bottom = clipBottom)
    }

    val cornerDp = if (frame.artworkCornerDp.isFinite()) frame.artworkCornerDp.coerceAtLeast(0f) else 0f
    return BackdropPatchPlacement(
        artworkBoundsInBackdrop = Rect(left = left, top = top, right = right, bottom = bottom),
        cornerDp = cornerDp,
        alpha = effectiveAlpha,
        viewportClipInBackdrop = clipInBackdrop,
    )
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
 * Blends the backdrop scrim alpha seamlessly when launching an album zoom directly from a lifted
 * floating preview card whose context menu dimmed the background at [openingScrimAlpha]:
 * - At `progress = 0f` (Frame 0 handoff): matches [openingScrimAlpha] 1:1 with zero brightness flash.
 * - Across `progress = 0f -> 1f`: smoothly transitions into [baseScrimAlpha].
 */
internal fun computePreviewOpeningScrimAlpha(
    progress: Float,
    openingScrimAlpha: Float,
    baseScrimAlpha: Float,
): Float {
    val safeStart = if (openingScrimAlpha.isFinite()) openingScrimAlpha.coerceIn(0f, 1f) else 0f
    val safeBase = if (baseScrimAlpha.isFinite()) baseScrimAlpha.coerceIn(0f, 1f) else 0f
    if (safeStart <= 0f) return safeBase
    val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    return lerp(safeStart, safeBase, JellyPhysics.smoothstep(p)).coerceIn(0f, 1f)
}

internal const val DRAG_CORNER_RAMP_PROGRESS_SPAN: Float = 0.04f
internal const val DRAG_CORNER_RAMP_OFFSET_DP: Float = 24f

/**
 * Maps a raw `1 -> 0` drag-dismiss `CLOSING` spring progress back into the unified `[0, 1]`
 * visual scale domain (`releaseScale -> 0`) so detail opacity, top-chrome opacity, shadow,
 * border, and Layer-0 underlay curves stay C0-continuous across the `DRAGGING -> CLOSING`
 * finger-lift handoff instead of snapping back up to `1.0f`.
 */
internal fun computeDragDismissEffectiveProgress(
    phase: JellyZoomPhase,
    rawProgress: Float,
    closingOriginRect: Rect?,
    fullViewportWidthPx: Float,
): Float {
    val p = if (rawProgress.isFinite()) rawProgress.coerceIn(0f, 1f) else 0f
    if (
        phase != JellyZoomPhase.CLOSING ||
        closingOriginRect == null ||
        closingOriginRect.isEmpty ||
        !fullViewportWidthPx.isFinite() ||
        fullViewportWidthPx <= 1f
    ) {
        return p
    }
    val originW = closingOriginRect.width
    if (!originW.isFinite() || originW <= 0f) return p
    val releaseScale = (originW / fullViewportWidthPx).coerceIn(0f, 1f)
    return (p * releaseScale).coerceIn(0f, 1f)
}

/**
 * Smoothly ramps the dragged card's outer corner radius from `0f` at full-screen rest
 * (`p = 1f, offset = 0`) to [baseCornerRadiusPx] as the card detaches from the display bezel
 * during [JellyZoomPhase.DRAGGING] / [JellyZoomPhase.CANCELING], eliminating Frame-0 corner snap
 * and bright bezel-corner wedges.
 */
internal fun computeDragStartCornerRadiusPx(
    phase: JellyZoomPhase,
    rawProgress: Float,
    offsetPx: Offset,
    baseCornerRadiusPx: Float,
    densityPxPerDp: Float,
): Float {
    val safeBase = if (baseCornerRadiusPx.isFinite()) baseCornerRadiusPx.coerceAtLeast(0f) else 0f
    if (phase != JellyZoomPhase.DRAGGING && phase != JellyZoomPhase.CANCELING) return safeBase
    if (safeBase <= 0f) return 0f
    val p = if (rawProgress.isFinite()) rawProgress.coerceIn(0f, 1f) else 0f
    val dp = if (densityPxPerDp.isFinite()) densityPxPerDp.coerceAtLeast(1f) else 1f
    val dx = if (offsetPx.x.isFinite()) offsetPx.x else 0f
    val dy = if (offsetPx.y.isFinite()) offsetPx.y else 0f
    val detachFromScale = ((1f - p) / DRAG_CORNER_RAMP_PROGRESS_SPAN).coerceIn(0f, 1f)
    val detachFromOffset = (hypot(dx, dy) / (DRAG_CORNER_RAMP_OFFSET_DP * dp)).coerceIn(0f, 1f)
    val detachT = JellyPhysics.smoothstep(maxOf(detachFromScale, detachFromOffset))
    return safeBase * detachT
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
    isOpeningFromFloatingPreview: Boolean = false,
    openingScrimAlpha: Float = 0f, isDynamicFullBleed: Boolean = false,
): JellyZoomFrame {
    val p = if (rawProgress.isFinite()) rawProgress.coerceIn(0f, 1f) else 0f
    val dp = densityPxPerDp.coerceAtLeast(1f)
    val effectiveProgress = computeDragDismissEffectiveProgress(
        phase = phase,
        rawProgress = p,
        closingOriginRect = closingOriginRect,
        fullViewportWidthPx = fullRect.width,
    )
    val refinedTopChrome = computeAlbumTopChromeAlpha(
        phase = phase,
        progress = effectiveProgress,
        settledHandoffLatched = settledHandoffLatched,
        isHandingOffToNavPush = isHandingOffToNavPush,
    )
    val refinedDetailAlpha = computeAlbumDetailContentAlpha(
        phase = phase,
        progress = effectiveProgress,
        settledHandoffLatched = settledHandoffLatched,
        isHandingOffToNavPush = isHandingOffToNavPush,
        baseDetailAlpha = baseFrame.detailContentAlpha,
    )
    val refinedSourceOverlayAlpha = if (isOpeningFromFloatingPreview) {
        0f
    } else {
        computeHeroSourceOverlayAlpha(
            phase = phase,
            progress = p,
            settledHandoffLatched = settledHandoffLatched,
            sharedArtworkAlpha = baseFrame.sharedArtworkAlpha,
            baseSourceOverlayAlpha = baseFrame.sourceOverlayAlpha,
        )
    }
    val refinedBackdropScrimAlpha = if (isOpeningFromFloatingPreview) {
        computePreviewOpeningScrimAlpha(
            progress = p,
            openingScrimAlpha = openingScrimAlpha,
            baseScrimAlpha = baseFrame.backdropScrimAlpha,
        )
    } else {
        baseFrame.backdropScrimAlpha
    }

    if (phase != JellyZoomPhase.CLOSING || closingOriginRect == null || closingOriginRect.isEmpty || isDynamicFullBleed) {
        val refinedCornerPx = computeDragStartCornerRadiusPx(
            phase = phase,
            rawProgress = p,
            offsetPx = offsetPx,
            baseCornerRadiusPx = baseFrame.containerCornerRadiusPx,
            densityPxPerDp = dp,
        )
        return baseFrame.copy(
            containerCornerRadiusPx = refinedCornerPx,
            topChromeAlpha = refinedTopChrome,
            detailContentAlpha = refinedDetailAlpha,
            backdropScrimAlpha = refinedBackdropScrimAlpha,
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
    val startContainerCornerPx = (closingOriginCornerPx ?: baseFrame.containerCornerRadiusPx).coerceAtLeast(0f)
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

internal fun rectMaxDelta(a: Rect, b: Rect): Float = maxOf(
    abs(a.left - b.left),
    abs(a.top - b.top),
    abs(a.right - b.right),
    abs(a.bottom - b.bottom),
)

internal fun optionalRectMaxDelta(a: Rect?, b: Rect?): Float = when {
    a == null && b == null -> 0f
    a == null || b == null -> Float.MAX_VALUE
    else -> rectMaxDelta(a, b)
}

internal enum class AlbumPagePullDismissDecision {
    UNDECIDED,
    LOCK_DISMISS,
    YIELD,
}

internal const val ALBUM_PAGE_PULL_VERTICAL_DOMINANCE_RATIO: Float = 1.2f
internal const val ALBUM_PAGE_PULL_OVERSCROLL_EPSILON_PX: Float = 0.5f

/**
 * Returns `true` iff the album detail list is strictly resting at its very top edge with no active
 * Mochi overscroll displacement (`index == 0`, `offset == 0`, `|overscrollY| <= 0.5px`).
 */
internal fun isAlbumListSettledAtTop(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    overscrollOffsetYPx: Float,
    overscrollEpsilonPx: Float = ALBUM_PAGE_PULL_OVERSCROLL_EPSILON_PX,
): Boolean {
    if (firstVisibleItemIndex != 0 || firstVisibleItemScrollOffset != 0) return false
    if (!overscrollOffsetYPx.isFinite()) return false
    val safeEpsilon = if (overscrollEpsilonPx.isFinite()) {
        overscrollEpsilonPx.coerceAtLeast(0f)
    } else {
        ALBUM_PAGE_PULL_OVERSCROLL_EPSILON_PX
    }
    return abs(overscrollOffsetYPx) <= safeEpsilon
}

/**
 * Pure gesture arbitration for full-page Album Detail pull-to-dismiss while settled at the top:
 * - Requires both [isAtTopAtDown] (latched on `ACTION_DOWN`) and [isCurrentlyAtTop] to hold so
 *   gestures starting while scrolled down or mid-Mochi-rebound always yield to scrolling + bounce.
 * - Stays [AlbumPagePullDismissDecision.UNDECIDED] within [touchSlopPx] on both axes so taps,
 *   double-taps, and press-and-hold menus are never disturbed.
 * - Locks [AlbumPagePullDismissDecision.LOCK_DISMISS] strictly when downward travel exceeds
 *   [touchSlopPx] and dominates horizontal travel (`totalDyPx > abs(totalDxPx) * 1.2f`).
 * - Immediately [AlbumPagePullDismissDecision.YIELD]s on upward scroll, horizontal swipe
 *   (`TrackSwipeActionRow`, edge back, cover horizontal drag), or shallow-diagonal movement.
 */
internal fun evaluateAlbumPagePullDismissLock(
    isAtTopAtDown: Boolean,
    isCurrentlyAtTop: Boolean,
    isBlocked: Boolean,
    totalDxPx: Float,
    totalDyPx: Float,
    touchSlopPx: Float,
    verticalDominanceRatio: Float = ALBUM_PAGE_PULL_VERTICAL_DOMINANCE_RATIO,
): AlbumPagePullDismissDecision {
    if (!isAtTopAtDown || !isCurrentlyAtTop || isBlocked) {
        return AlbumPagePullDismissDecision.YIELD
    }
    if (!totalDxPx.isFinite() || !totalDyPx.isFinite()) {
        return AlbumPagePullDismissDecision.YIELD
    }
    val slop = if (touchSlopPx.isFinite()) touchSlopPx.coerceAtLeast(1f) else 1f
    val ratio = if (verticalDominanceRatio.isFinite()) {
        verticalDominanceRatio.coerceAtLeast(1f)
    } else {
        ALBUM_PAGE_PULL_VERTICAL_DOMINANCE_RATIO
    }
    val absX = abs(totalDxPx)
    val absY = abs(totalDyPx)

    if (absX <= slop && absY <= slop) {
        return AlbumPagePullDismissDecision.UNDECIDED
    }
    if (totalDyPx > slop && totalDyPx > absX * ratio) {
        return AlbumPagePullDismissDecision.LOCK_DISMISS
    }
    return AlbumPagePullDismissDecision.YIELD
}

internal const val BROWSE_BACKDROP_CLOSE_TAIL_FREEZE_PROGRESS: Float = 0.06f
internal const val BROWSE_BACKDROP_ABOVE_DOCK_FREEZE_PROGRESS: Float = 0.22f

/**
 * Decides whether Layer 0's full-screen `liquidBackdrop` should freeze recording during a quiet
 * zoom or anchor close tail so sub-pixel cover landing does not trigger 120Hz full-screen
 * re-records and bottom-dock blur/lens re-bakes:
 * - Always returns `false` when not closing, when the user is actively scrolling Layer 0, or when
 *   [closeProgress] is non-finite.
 * - Returns `true` during the final sub-pixel landing window (`closeProgress <= 0.06f`), where
 *   remaining motion is imperceptible through the dock blur.
 * - Returns `true` during `closeProgress <= 0.22f` when the closing detail page has already faded
 *   out and the landing target card sits strictly above the bottom dock exclusion band.
 */
internal fun shouldFreezeBrowseBackdropDuringCloseTail(
    isClosing: Boolean,
    closeProgress: Float,
    isUserScrolling: Boolean,
    targetBottomInHostPx: Float,
    viewportHeightPx: Float,
    dockExclusionHeightPx: Float,
): Boolean {
    if (!isClosing || isUserScrolling || !closeProgress.isFinite()) return false
    val p = closeProgress.coerceIn(0f, 1f)
    if (p <= BROWSE_BACKDROP_CLOSE_TAIL_FREEZE_PROGRESS) return true
    if (
        p <= BROWSE_BACKDROP_ABOVE_DOCK_FREEZE_PROGRESS &&
        targetBottomInHostPx.isFinite() &&
        viewportHeightPx.isFinite() &&
        viewportHeightPx > 1f &&
        dockExclusionHeightPx.isFinite() &&
        dockExclusionHeightPx >= 0f &&
        targetBottomInHostPx < viewportHeightPx - dockExclusionHeightPx
    ) {
        return true
    }
    return false
}
