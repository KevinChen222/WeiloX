package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.amplayer.navidrome.core.jelly.JellyZoomFrame
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.jelly.JellyZoomTransitionMath

/**
 * Host-local geometry shared by the active session frame and every retiring flight frame.
 */
internal data class AlbumZoomHostFrameGeometry(
    val fullRect: Rect,
    val fallbackHeroRect: Rect,
    val screenCornerPx: Float,
    val densityPxPerDp: Float,
)

internal fun resolveAlbumZoomHostFrameGeometry(
    hostViewportSize: Size,
    densityPxPerDp: Float,
    screenCornerRadiusPx: Float,
    defaultHeroBoundsInHost: Rect,
    heroVisibleTopBoundaryPx: Float,
): AlbumZoomHostFrameGeometry? {
    val fullW = hostViewportSize.width
    val fullH = hostViewportSize.height
    if (!fullW.isFinite() || !fullH.isFinite() || fullW <= 0f || fullH <= 0f) {
        return null
    }
    val dp = if (densityPxPerDp.isFinite() && densityPxPerDp > 0f) densityPxPerDp else 1f
    val effectiveScreenCornerPx = if (screenCornerRadiusPx.isFinite() && screenCornerRadiusPx > 0f) {
        screenCornerRadiusPx
    } else {
        36f * dp
    }
    val fallbackHeroRect = defaultHeroBoundsInHost.takeIf { !it.isEmpty } ?: run {
        val defaultHeroSizePx = (fullW * 0.677f).coerceIn(240f * dp, 304f * dp)
        val estimatedStatusBarTopPx = (heroVisibleTopBoundaryPx - 50f * dp).coerceAtLeast(0f)
        val defaultHeroTopPx = estimatedStatusBarTopPx + 74f * dp
        Rect(
            left = (fullW - defaultHeroSizePx) * 0.5f,
            top = defaultHeroTopPx,
            right = (fullW + defaultHeroSizePx) * 0.5f,
            bottom = defaultHeroTopPx + defaultHeroSizePx,
        )
    }
    return AlbumZoomHostFrameGeometry(
        fullRect = Rect(0f, 0f, fullW, fullH),
        fallbackHeroRect = fallbackHeroRect,
        screenCornerPx = effectiveScreenCornerPx,
        densityPxPerDp = dp,
    )
}

internal fun resolveAlbumZoomFrameFor(
    geometry: AlbumZoomHostFrameGeometry,
    hostOriginInRoot: Offset,
    p: Float,
    offset: Offset,
    phase: JellyZoomPhase,
    latched: Boolean,
    handoff: Boolean,
    useOpeningOrigin: Boolean,
    openingScrimAlpha: Float,
    heroRect: Rect,
    sourceBoundsInRoot: Rect,
    sourceVisibleBoundsInRoot: Rect?,
    sourceCornerDp: Float,
    closingOriginRect: Rect?,
    closingOriginCornerPx: Float?,
    closingFromScrolledHero: Boolean,
    closingFromMidOpen: Boolean,
    reversingFromTightClose: Boolean,
    memo: AlbumZoomFrameMemo,
    isDynamicFullBleed: Boolean = false,
): JellyZoomFrame? {
    val fullRect = geometry.fullRect
    val dp = geometry.densityPxPerDp
    val liveSourceRect = Rect(
        left = sourceBoundsInRoot.left - hostOriginInRoot.x,
        top = sourceBoundsInRoot.top - hostOriginInRoot.y,
        right = sourceBoundsInRoot.right - hostOriginInRoot.x,
        bottom = sourceBoundsInRoot.bottom - hostOriginInRoot.y,
    )
    val liveSourceVisibleRect = if (useOpeningOrigin) {
        null
    } else {
        sourceVisibleBoundsInRoot?.let { visible ->
            Rect(
                left = visible.left - hostOriginInRoot.x,
                top = visible.top - hostOriginInRoot.y,
                right = visible.right - hostOriginInRoot.x,
                bottom = visible.bottom - hostOriginInRoot.y,
            )
        }
    }
    return memo.getOrCompute(
        p = p,
        offset = offset,
        phase = phase,
        latched = latched,
        source = liveSourceRect,
        sourceVisible = liveSourceVisibleRect,
        hero = heroRect,
        full = fullRect,
        closingOrigin = closingOriginRect,
        closingCorner = closingOriginCornerPx,
        closingFromScrolledHero = closingFromScrolledHero,
        closingFromMidOpen = closingFromMidOpen,
        reversingFromTightClose = reversingFromTightClose,
        sourceCornerDp = sourceCornerDp,
        screenCornerPx = geometry.screenCornerPx,
        densityPxPerDp = dp,
        isHandingOffToNavPush = handoff,
        isOpeningFromFloatingPreview = useOpeningOrigin,
        openingScrimAlpha = openingScrimAlpha,
        isDynamicFullBleed = isDynamicFullBleed,
    ) {
        val rawFrame = JellyZoomTransitionMath.computeFrame(
            rawProgress = p,
            offsetPx = offset,
            phase = phase,
            sourceArtworkRect = liveSourceRect,
            fullViewportRect = fullRect,
            targetHeroArtworkRect = heroRect,
            sourceCornerDp = sourceCornerDp,
            screenCornerRadiusPx = geometry.screenCornerPx,
            densityPxPerDp = dp,
            settledHandoffLatched = latched,
            closingOriginRect = closingOriginRect,
            closingOriginCornerPx = closingOriginCornerPx,
            sourceVisibleRect = liveSourceVisibleRect,
            closingFromScrolledHero = closingFromScrolledHero,
            closingFromMidOpen = closingFromMidOpen,
            reversingFromTightClose = reversingFromTightClose,
            isDynamicFullBleed = isDynamicFullBleed,
        )
        refineZoomFrameForHost(
            baseFrame = rawFrame,
            phase = phase,
            rawProgress = p,
            offsetPx = offset,
            sourceRect = liveSourceRect,
            heroRect = heroRect,
            fullRect = fullRect,
            closingOriginRect = closingOriginRect,
            closingOriginCornerPx = closingOriginCornerPx,
            sourceCornerDp = sourceCornerDp,
            targetHeroCornerDp = JellyZoomTransitionMath.DEFAULT_HERO_CORNER_DP,
            densityPxPerDp = dp,
            settledHandoffLatched = latched,
            isHandingOffToNavPush = handoff,
            isOpeningFromFloatingPreview = useOpeningOrigin,
            openingScrimAlpha = openingScrimAlpha,
            isDynamicFullBleed = isDynamicFullBleed,
        )
    }
}

internal class AlbumZoomFrameMemo {
    private var lastP: Float = Float.NaN
    private var lastOffset: Offset = Offset.Unspecified
    private var lastPhase: JellyZoomPhase? = null
    private var lastLatched: Boolean = false
    private var lastSource: Rect? = null
    private var lastSourceVisible: Rect? = null
    private var lastHero: Rect? = null
    private var lastFull: Rect? = null
    private var lastClosingOrigin: Rect? = null
    private var lastClosingCorner: Float? = null
    private var lastClosingFromScrolledHero: Boolean = false
    private var lastClosingFromMidOpen: Boolean = false
    private var lastReversingFromTightClose: Boolean = false
    private var lastSourceCornerDp: Float = Float.NaN
    private var lastScreenCornerPx: Float = Float.NaN
    private var lastDensityPxPerDp: Float = Float.NaN
    private var lastHandingOffToNavPush: Boolean = false
    private var lastOpeningFromFloatingPreview: Boolean = false
    private var lastOpeningScrimAlpha: Float = Float.NaN
    private var lastIsDynamicFullBleed: Boolean = false
    private var cached: JellyZoomFrame? = null

    fun clear() {
        cached = null
    }

    fun getOrCompute(
        p: Float,
        offset: Offset,
        phase: JellyZoomPhase,
        latched: Boolean,
        source: Rect,
        sourceVisible: Rect?,
        hero: Rect,
        full: Rect,
        closingOrigin: Rect?,
        closingCorner: Float?,
        closingFromScrolledHero: Boolean,
        closingFromMidOpen: Boolean,
        reversingFromTightClose: Boolean,
        sourceCornerDp: Float,
        screenCornerPx: Float,
        densityPxPerDp: Float,
        isHandingOffToNavPush: Boolean,
        isOpeningFromFloatingPreview: Boolean,
        openingScrimAlpha: Float,
        isDynamicFullBleed: Boolean = false,
        compute: () -> JellyZoomFrame,
    ): JellyZoomFrame {
        val prev = cached
        if (
            prev != null &&
            p == lastP &&
            offset == lastOffset &&
            phase == lastPhase &&
            latched == lastLatched &&
            source == lastSource &&
            sourceVisible == lastSourceVisible &&
            hero == lastHero &&
            full == lastFull &&
            closingOrigin == lastClosingOrigin &&
            closingCorner == lastClosingCorner &&
            closingFromScrolledHero == lastClosingFromScrolledHero &&
            closingFromMidOpen == lastClosingFromMidOpen &&
            reversingFromTightClose == lastReversingFromTightClose &&
            sourceCornerDp == lastSourceCornerDp &&
            screenCornerPx == lastScreenCornerPx &&
            densityPxPerDp == lastDensityPxPerDp &&
            isHandingOffToNavPush == lastHandingOffToNavPush &&
            isOpeningFromFloatingPreview == lastOpeningFromFloatingPreview &&
            openingScrimAlpha == lastOpeningScrimAlpha &&
            isDynamicFullBleed == lastIsDynamicFullBleed
        ) {
            return prev
        }
        val next = compute()
        lastP = p
        lastOffset = offset
        lastPhase = phase
        lastLatched = latched
        lastSource = source
        lastSourceVisible = sourceVisible
        lastHero = hero
        lastFull = full
        lastClosingOrigin = closingOrigin
        lastClosingCorner = closingCorner
        lastClosingFromScrolledHero = closingFromScrolledHero
        lastClosingFromMidOpen = closingFromMidOpen
        lastReversingFromTightClose = reversingFromTightClose
        lastSourceCornerDp = sourceCornerDp
        lastScreenCornerPx = screenCornerPx
        lastDensityPxPerDp = densityPxPerDp
        lastHandingOffToNavPush = isHandingOffToNavPush
        lastOpeningFromFloatingPreview = isOpeningFromFloatingPreview
        lastOpeningScrimAlpha = openingScrimAlpha
        lastIsDynamicFullBleed = isDynamicFullBleed
        cached = next
        return next
    }
}
