package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import com.amplayer.navidrome.core.designsystem.motion.AmSheetReboundPhysics
import com.amplayer.navidrome.core.designsystem.motion.MiniPlayerLandingRebound
import com.amplayer.navidrome.core.liquidglass.optics.BackdropTransitionPreviewState
import kotlin.math.abs

/**
 * Snapshot-backed browse scroll & discrete-navigation signal consumed by the floating Bottom Dock
 * to gate behind-dock luminance sampling strictly to post-scroll and discrete UI settles without
 * recomposing the root app shell.
 */
@Stable
class AmDockBackdropScrollSignal {
    private val activeScrollSources = LinkedHashSet<Any>()

    val transitionPreview: BackdropTransitionPreviewState = BackdropTransitionPreviewState()

    var isScrolling: Boolean by mutableStateOf(false)
        private set

    var sampleTriggerEpoch: Int by mutableIntStateOf(0)
        private set

    fun setSourceScrolling(sourceKey: Any, scrolling: Boolean) {
        val changed = if (scrolling) {
            activeScrollSources.add(sourceKey)
        } else {
            activeScrollSources.remove(sourceKey)
        }
        if (changed) {
            isScrolling = activeScrollSources.isNotEmpty()
        }
    }

    fun clearSource(sourceKey: Any) {
        if (activeScrollSources.remove(sourceKey)) {
            isScrolling = activeScrollSources.isNotEmpty()
        }
    }

    fun requestSettledSample() {
        sampleTriggerEpoch += 1
    }

    fun snapshotParentBackdrop() {
        transitionPreview.snapshotParentBackdrop()
    }

    fun previewSolidBackdropColor(color: Color) {
        transitionPreview.previewSolidBackdropColor(color)
    }

    fun restoreParentBackdropPreview() {
        transitionPreview.restoreParentBackdropPreview()
    }

    fun clearParentBackdropSnapshot() {
        transitionPreview.clearParentBackdropSnapshot()
    }
}

/**
 * Optional CompositionLocal supplying [AmDockBackdropScrollSignal] from the app browse stage to
 * [AmSplitGlassBottomDock] and [AmFloatingGlassTabBar].
 */
val LocalAmDockBackdropScrollSignal: ProvidableCompositionLocal<AmDockBackdropScrollSignal?> =
    compositionLocalOf { null }

/**
 * Crossfade alphas governing the continuous morph between the minimized single-icon circle
 * (`expandFraction = 0f`) and the expanded multi-tab capsule (`expandFraction = 1f`).
 */
@Immutable
internal data class AmTabCapsuleMorphAlphas(
    val collapsedIconAlpha: Float,
    val expandedTabsAlpha: Float,
    val lensVisibilityAlpha: Float,
)

internal fun computeTabCapsuleMorphAlphas(expandFraction: Float): AmTabCapsuleMorphAlphas {
    val p = if (expandFraction.isFinite()) expandFraction.coerceIn(0f, 1f) else 1f
    val collapsedAlpha = (1f - ((p - 0.20f) / 0.35f)).coerceIn(0f, 1f)
    val expandedAlpha = ((p - 0.55f) / 0.37f).coerceIn(0f, 1f)
    val lensAlpha = ((p - 0.35f) / 0.40f).coerceIn(0f, 1f)
    return AmTabCapsuleMorphAlphas(
        collapsedIconAlpha = collapsedAlpha,
        expandedTabsAlpha = expandedAlpha,
        lensVisibilityAlpha = lensAlpha,
    )
}

/**
 * Unified Mochi `MochiMotionTokens.Present` spring tokens driving the synchronized scroll-collapse
 * & restore choreography of the split bottom dock (Left Tab capsule, Right Search circle, and
 * MiniPlayer accessory capsule share one clock, mirroring `MochiTabBar.kt` / `tabBarFrame`).
 */
internal const val DOCK_SCROLL_COLLAPSE_DAMPING: Float = 0.86f
internal const val DOCK_SCROLL_COLLAPSE_STIFFNESS: Float = 223.80f

/**
 * Unified single-clock layout frame (px) for all three floating capsules in [AmSplitGlassBottomDock]
 * across scroll collapse (`collapseProgress = 0f -> 1f`) and restore (`1f -> 0f`), directly aligned
 * with Mochi's `tabBarFrame` (`lerpRect` + `placedAt`) so every capsule glides in exact lockstep
 * with zero non-uniform `scaleX` distortion on the MiniPlayer or Search circle.
 */
@Immutable
data class AmSplitDockCollapseFrame(
    val leftTabLeftPx: Float,
    val leftTabWidthPx: Float,
    val leftTabHeightPx: Float,
    val searchRightInsetPx: Float,
    val searchSizePx: Float,
    val miniPlayerLeftPx: Float,
    val miniPlayerBottomOffsetPx: Float,
    val miniPlayerWidthPx: Float,
    val miniPlayerHeightPx: Float,
    val rowExpandFraction: Float,
)

/**
 * Pure Kotlin single-clock layout solver matching Mochi `MochiTabBar.kt`'s `tabBarFrame`:
 * interpolates the expanded stacked two-tier dock (`collapseProgress = 0f`) and collapsed inline
 * single-row dock (`collapseProgress = 1f`) linearly on one unified spring clock while guarding
 * against non-finite inputs and preserving positive capsule bounds across subtle spring settle.
 */
fun computeSplitDockCollapseFrame(
    containerWidthPx: Float,
    stackedInsetPx: Float,
    compactInsetPx: Float,
    regularTabHeightPx: Float,
    compactRowHeightPx: Float,
    regularMiniHeightPx: Float,
    chromeGapPx: Float,
    inlineGapPx: Float,
    minStackedMiniWidthPx: Float,
    minInlineMiniWidthPx: Float,
    collapseProgress: Float,
): AmSplitDockCollapseFrame {
    val safeCompactRow = if (compactRowHeightPx.isFinite()) compactRowHeightPx.coerceAtLeast(1f) else 44f
    val safeRegularTab = if (regularTabHeightPx.isFinite()) regularTabHeightPx.coerceAtLeast(safeCompactRow) else 54f
    val safeMiniHeight = if (regularMiniHeightPx.isFinite()) regularMiniHeightPx.coerceAtLeast(1f) else safeCompactRow
    val safeChromeGap = if (chromeGapPx.isFinite()) chromeGapPx.coerceAtLeast(0f) else 7f
    val safeInlineGap = if (inlineGapPx.isFinite()) inlineGapPx.coerceAtLeast(0f) else 7f
    val safeStackedInset = if (stackedInsetPx.isFinite()) stackedInsetPx.coerceAtLeast(0f) else 0f
    val safeCompactInset = if (compactInsetPx.isFinite()) compactInsetPx.coerceAtLeast(0f) else 0f
    val safeMinStacked = if (minStackedMiniWidthPx.isFinite()) minStackedMiniWidthPx.coerceAtLeast(1f) else 160f
    val safeMinInline = if (minInlineMiniWidthPx.isFinite()) minInlineMiniWidthPx.coerceAtLeast(1f) else 120f
    val safeContainerW = if (containerWidthPx.isFinite()) {
        containerWidthPx.coerceAtLeast(safeCompactRow * 2f + safeInlineGap * 2f + safeMinInline)
    } else {
        safeCompactRow * 2f + safeInlineGap * 2f + safeMinInline
    }
    // Allow subtle ~3% organic spring overshoot on spatial coordinates (Mochi `Present` peaks at
    // ~0.5% overshoot) while keeping `rowExpandFraction` strictly inside `[0f, 1f]`.
    val rawP = if (collapseProgress.isFinite()) collapseProgress.coerceIn(-0.03f, 1.03f) else 0f
    val clampedP = rawP.coerceIn(0f, 1f)
    val rowExpand = (1f - clampedP).coerceIn(0f, 1f)

    val stackedWidth = (safeContainerW - safeStackedInset * 2f).coerceAtLeast(safeMinStacked)
    val fullLeftTabWidth = (stackedWidth - safeRegularTab - safeInlineGap).coerceAtLeast(safeCompactRow)
    val inlineStart = safeCompactInset + safeCompactRow + safeInlineGap
    val inlineWidth = (safeContainerW - safeCompactInset * 2f - safeCompactRow * 2f - safeInlineGap * 2f)
        .coerceAtLeast(safeMinInline)
    val regularBottomOffset = safeRegularTab + safeChromeGap

    val leftTabLeft = lerp(safeStackedInset, safeCompactInset, clampedP)
    val leftTabWidth = lerp(fullLeftTabWidth, safeCompactRow, clampedP).coerceAtLeast(safeCompactRow)
    val leftTabHeight = lerp(safeRegularTab, safeCompactRow, clampedP).coerceAtLeast(safeCompactRow)
    val searchRightInset = lerp(safeStackedInset, safeCompactInset, clampedP)
    val searchSize = lerp(safeRegularTab, safeCompactRow, clampedP).coerceAtLeast(safeCompactRow)

    val miniLeft = lerp(safeStackedInset, inlineStart, rawP).coerceAtLeast(0f)
    val miniWidth = lerp(stackedWidth, inlineWidth, rawP).coerceIn(
        safeMinInline.coerceAtMost(inlineWidth),
        safeContainerW,
    )
    val miniBottomOffset = lerp(regularBottomOffset, 0f, rawP)

    return AmSplitDockCollapseFrame(
        leftTabLeftPx = leftTabLeft,
        leftTabWidthPx = leftTabWidth,
        leftTabHeightPx = leftTabHeight,
        searchRightInsetPx = searchRightInset,
        searchSizePx = searchSize,
        miniPlayerLeftPx = miniLeft,
        miniPlayerBottomOffsetPx = miniBottomOffset,
        miniPlayerWidthPx = miniWidth,
        miniPlayerHeightPx = safeMiniHeight,
        rowExpandFraction = rowExpand,
    )
}

/**
 * Calibrated spring parameters for morphing between the split TabBar + circular Search button
 * and the expanded Search Bar capsule (plus left return-tab circle and right `✕` close circle).
 */
internal const val DOCK_SEARCH_MORPH_DAMPING: Float = 0.85f
internal const val DOCK_SEARCH_MORPH_STIFFNESS: Float = 340f
internal const val DOCK_SEARCH_AUX_CIRCLE_DAMPING: Float = 0.88f
internal const val DOCK_SEARCH_AUX_CIRCLE_STIFFNESS: Float = 420f

/**
 * Resolved horizontal geometry & visibility frame for all three bottom-row capsules in
 * [AmSplitGlassBottomDock] across normal tab mode, scroll-minimized inline mode, Search Browse,
 * Search Active with keyboard open, and Search Active with keyboard dismissed.
 *
 * All X coordinates are relative to the start of the inner content span (`extraHorizontalInset`).
 */
@Immutable
internal data class AmSplitDockSearchRowGeometry(
    val leftCapsuleWidthDp: Float,
    val leftCapsuleAlpha: Float,
    val leftCapsuleScale: Float,
    val searchCapsuleStartDp: Float,
    val searchCapsuleWidthDp: Float,
    val searchContentAlpha: Float,
    val closeButtonStartDp: Float,
    val closeButtonWidthDp: Float,
    val closeButtonAlpha: Float,
    val closeButtonScale: Float,
)

/**
 * Pure Kotlin layout solver for [AmSplitGlassBottomDock]'s bottom row across every state and
 * mid-flight transition:
 * - State A (`searchBarExpand = 0`): left tab capsule + `gapDp` + right circular `🔍` button
 *   (supports `compactBlend` scroll minimization with zero change to existing math).
 * - State B (`searchBarExpand = 1, searchCloseExpand = 0, searchLeftHide = 0`): left circular
 *   previous-tab button + `gapDp` + wide Search Bar pill filling the remaining width.
 * - State C (`searchBarExpand = 1, searchCloseExpand = 1, searchLeftHide = 1`): left tab circle
 *   collapsed away, wide Search Bar pill starting at `0dp` + `gapDp` + right circular `✕` button.
 * - State D (`searchBarExpand = 1, searchCloseExpand = 1, searchLeftHide = 0`): left circular
 *   previous-tab button + `gapDp` + middle Search Bar pill + `gapDp` + right circular `✕` button.
 *
 * Across the entire `searchBarExpand` sweep (`0f..1f`) when `compactBlend == 0`, the gap between
 * the shrinking left tab capsule and the expanding search capsule remains strictly constant at
 * `gapDp` with zero overlap and zero drift.
 */
internal fun computeSplitDockSearchRowGeometry(
    contentWidthDp: Float,
    circleSizeDp: Float,
    gapDp: Float,
    compactBlend: Float,
    searchBarExpand: Float,
    searchCloseExpand: Float,
    searchLeftHide: Float,
): AmSplitDockSearchRowGeometry {
    val safeCircle = if (circleSizeDp.isFinite()) circleSizeDp.coerceAtLeast(32f) else 44f
    val safeGap = if (gapDp.isFinite()) gapDp.coerceAtLeast(0f) else DOCK_HORIZONTAL_GAP_DP
    val safeWidth = if (contentWidthDp.isFinite()) {
        contentWidthDp.coerceAtLeast(safeCircle * 2f + safeGap)
    } else {
        safeCircle * 2f + safeGap
    }
    val cBlend = if (compactBlend.isFinite()) compactBlend.coerceIn(0f, 1f) else 0f
    val sExpand = if (searchBarExpand.isFinite()) searchBarExpand.coerceIn(0f, 1f) else 0f
    val closeExp = if (searchCloseExpand.isFinite()) searchCloseExpand.coerceIn(0f, 1f) else 0f
    val leftHide = if (searchLeftHide.isFinite()) searchLeftHide.coerceIn(0f, 1f) else 0f

    val regularLeftFullWidth = (safeWidth - safeCircle - safeGap).coerceAtLeast(safeCircle)
    val normalLeftWidth = lerp(safeCircle, regularLeftFullWidth, 1f - cBlend)
    val leftCapsuleWidth = lerp(normalLeftWidth, safeCircle, sExpand)

    val effectiveLeftHide = leftHide * sExpand
    val leftCirclePresence = (1f - effectiveLeftHide).coerceIn(0f, 1f)
    val leftCapsuleAlpha = (1f - effectiveLeftHide * 1.45f).coerceIn(0f, 1f)
    val leftCapsuleScale = lerp(1f, 0.56f, effectiveLeftHide)

    val leftSearchFootprint = (safeCircle + safeGap) * leftCirclePresence
    val effectiveCloseExpand = closeExp * sExpand
    val closeSearchFootprint = (safeCircle + safeGap) * effectiveCloseExpand

    val expandedSearchStart = leftSearchFootprint
    val expandedSearchEnd = (safeWidth - closeSearchFootprint)
        .coerceAtLeast(expandedSearchStart + safeCircle)
    val collapsedSearchStart = safeWidth - safeCircle
    val collapsedSearchEnd = safeWidth

    val actualSearchStart = lerp(collapsedSearchStart, expandedSearchStart, sExpand)
    val actualSearchEnd = lerp(collapsedSearchEnd, expandedSearchEnd, sExpand)
    val actualSearchWidth = (actualSearchEnd - actualSearchStart).coerceAtLeast(safeCircle)

    val searchContentAlpha = AmJellyPhysics.smoothstep(((sExpand - 0.28f) / 0.52f).coerceIn(0f, 1f))
    val closeAlpha = AmJellyPhysics.smoothstep(((effectiveCloseExpand - 0.12f) / 0.72f).coerceIn(0f, 1f))
    val closeScale = lerp(0.56f, 1f, effectiveCloseExpand)

    return AmSplitDockSearchRowGeometry(
        leftCapsuleWidthDp = leftCapsuleWidth,
        leftCapsuleAlpha = leftCapsuleAlpha,
        leftCapsuleScale = leftCapsuleScale,
        searchCapsuleStartDp = actualSearchStart,
        searchCapsuleWidthDp = actualSearchWidth,
        searchContentAlpha = searchContentAlpha,
        closeButtonStartDp = (safeWidth - safeCircle).coerceAtLeast(0f),
        closeButtonWidthDp = safeCircle,
        closeButtonAlpha = closeAlpha,
        closeButtonScale = closeScale,
    )
}

/**
 * Computes C1-continuous upward pixel lift for the bottom dock Search Bar when the soft keyboard
 * (`imeBottomPx`) rises above the system navigation bar (`navBarBottomPx`).
 *
 * Returns `0` when the keyboard is below or flush with the navigation bar and smoothly adds up to
 * [extraGapPx] breathing clearance above the keyboard without any step discontinuity.
 */
fun computeDockSearchImeLiftPx(
    imeBottomPx: Int,
    navBarBottomPx: Int,
    extraGapPx: Int,
): Int {
    val excess = (imeBottomPx - navBarBottomPx).coerceAtLeast(0)
    if (excess <= 0) return 0
    val safeGap = extraGapPx.coerceAtLeast(0)
    if (safeGap == 0) return excess
    val smoothGap = ((excess.toLong() * safeGap.toLong()) / (excess.toLong() + safeGap.toLong())).toInt()
    return excess + smoothGap
}

/**
 * Returns `true` when a finger pressing the minimized left tab circle slides rightward past
 * [slideThresholdPx] without moving predominantly vertically.
 */
internal fun shouldTriggerMinimizedSlideExpand(
    totalDxPx: Float,
    totalDyPx: Float,
    slideThresholdPx: Float,
): Boolean {
    if (!totalDxPx.isFinite() || !totalDyPx.isFinite() || !slideThresholdPx.isFinite()) return false
    val threshold = slideThresholdPx.coerceAtLeast(1f)
    return totalDxPx > threshold && abs(totalDyPx) <= totalDxPx * 1.15f
}

/**
 * Returns `true` when a finger pressing the minimized left tab circle drags predominantly vertically
 * past [cancelThresholdPx], cancelling the hold-to-expand timer.
 */
internal fun shouldCancelMinimizedHold(
    totalDxPx: Float,
    totalDyPx: Float,
    cancelThresholdPx: Float,
): Boolean {
    if (!totalDxPx.isFinite() || !totalDyPx.isFinite() || !cancelThresholdPx.isFinite()) return false
    val threshold = cancelThresholdPx.coerceAtLeast(1f)
    return abs(totalDyPx) > threshold && abs(totalDyPx) > abs(totalDxPx) * 1.35f
}

/**
 * Force-proportional sympathetic landing squeeze for the bottom dock & search button when the
 * Now Playing sheet collapses onto the MiniPlayer (`rawSheetProgress < 0f`).
 *
 * When the dock is minimized/collapsed (`isDockMinimized == true` or `compactBlend >= 0.999f`),
 * the MiniPlayer sits inline between the side circles rather than above the dock, so the squeeze
 * attenuates smoothly to identity (`translationYDp = 0f, scaleX = 1f, scaleY = 1f`).
 */
internal fun computeTabBarSympathyCushion(
    rawSheetProgress: Float,
    isDockMinimized: Boolean = false,
    compactBlend: Float = if (isDockMinimized) 1f else 0f,
): MiniPlayerLandingRebound {
    if (isDockMinimized || !(rawSheetProgress < 0f)) return MiniPlayerLandingRebound.Rest
    val clampedCompact = if (compactBlend.isFinite()) compactBlend.coerceIn(0f, 1f) else 1f
    val intensity = (1f - clampedCompact).coerceIn(0f, 1f)
    if (intensity <= 0.001f) return MiniPlayerLandingRebound.Rest
    val bounce = AmSheetReboundPhysics.decomposeOvershoot(rawSheetProgress).collapseBounce
    if (bounce <= 0.0001f) return MiniPlayerLandingRebound.Rest
    val j = AmJellyPhysics.computeSympathyJelly(bounce, intensity = intensity)
    return MiniPlayerLandingRebound(
        translationYDp = j.translationYDp,
        scaleX = j.scaleX,
        scaleY = j.scaleY,
    )
}
