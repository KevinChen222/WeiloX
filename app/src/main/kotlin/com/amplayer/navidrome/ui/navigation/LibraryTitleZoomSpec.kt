package com.amplayer.navidrome.ui.navigation

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import com.amplayer.navidrome.ui.LibrarySubPage

/**
 * Semantic key identifying a Library list entry whose title text (and optional leading icon)
 * acts as the shared-element zoom anchor into its destination sub-list page and back.
 *
 * Keys are intentionally value-based so entries survive lazy-list recycling, category reordering,
 * and screen unmount/remount across arbitrarily deep multi-level navigation stacks.
 */
@Immutable
sealed interface LibraryTitleZoomKey {
    @Immutable
    data class Category(val subPage: LibrarySubPage) : LibraryTitleZoomKey

    @Immutable
    data object Downloads : LibraryTitleZoomKey

    @Immutable
    data class Genre(val genreName: String) : LibraryTitleZoomKey

    @Immutable
    data class LocalFolder(
        val rootId: String,
        val relativePath: String,
    ) : LibraryTitleZoomKey
}

/**
 * Maps a [BrowseRoute] to the [LibraryTitleZoomKey] of the entry row that opens it, or `null`
 * when the route does not participate in the Library title-anchored zoom transition.
 */
fun libraryTitleZoomKeyForBrowseRoute(route: BrowseRoute): LibraryTitleZoomKey? = when (route) {
    is BrowseRoute.LibrarySub -> when (val page = route.page) {
        LibrarySubPage.ALL_PLAYLISTS,
        LibrarySubPage.ALL_ARTISTS,
        LibrarySubPage.ALL_ALBUMS,
        LibrarySubPage.ALL_SONGS,
        LibrarySubPage.ALL_GENRES,
        LibrarySubPage.STARRED,
        LibrarySubPage.MUSIC_FOLDERS,
        LibrarySubPage.ALL_PODCASTS,
        is LibrarySubPage.CUSTOM_SECTION,
        -> LibraryTitleZoomKey.Category(page)

        is LibrarySubPage.GENRE_DETAIL -> LibraryTitleZoomKey.Genre(page.genreName)

        is LibrarySubPage.LOCAL_FOLDER -> LibraryTitleZoomKey.LocalFolder(
            rootId = page.rootId,
            relativePath = page.relativePath,
        )

        LibrarySubPage.GENRE_ALBUMS -> null
    }
    else -> null
}

/**
 * Verifies whether a registered source row's [sourceParentRoute] matches the expected
 * [expectedParentRoute] of the current navigation transition, preventing multi-level jumps
 * (such as breadcrumb unwinding across skipped levels or tab-root resets) from zooming toward
 * an entry that does not belong to the revealed list.
 */
internal fun libraryTitleZoomParentMatches(
    sourceParentRoute: BrowseRoute?,
    expectedParentRoute: BrowseRoute?,
): Boolean {
    if (sourceParentRoute == null || expectedParentRoute == null) return true
    if (sourceParentRoute is BrowseRoute.LibrarySub && expectedParentRoute is BrowseRoute.LibrarySub) {
        val srcPage = sourceParentRoute.page
        val expPage = expectedParentRoute.page
        if (srcPage is LibrarySubPage.LOCAL_FOLDER && expPage is LibrarySubPage.LOCAL_FOLDER) {
            return srcPage.rootId == expPage.rootId && srcPage.relativePath == expPage.relativePath
        }
    }
    return sourceParentRoute == expectedParentRoute
}

/** Visual specification for the leading icon that accompanies the shared title during flight. */
@Immutable
data class LibraryTitleZoomIconVisual(
    val icon: ImageVector,
    val tint: Color,
    val containerColor: Color? = null,
    val containerCornerDp: Float = 0f,
    val slotSizeDp: Float = 28f,
    val iconSizeDp: Float = 22f,
)

/**
 * Latched source-row visual payload captured from the originating list item so the flying overlay
 * can render pixel-identical text and leading icon with zero per-frame font reflow.
 */
@Immutable
data class LibraryTitleZoomSourcePayload(
    val key: LibraryTitleZoomKey,
    val parentRoute: BrowseRoute,
    val sourceId: String,
    val label: String,
    val textStyle: TextStyle,
    val textColor: Color,
    val iconVisual: LibraryTitleZoomIconVisual? = null,
    val topChromeKey: AlbumZoomTopChromeKey? = null,
)

/** Source-row geometry translated into the transition host's unscaled local coordinate space. */
@Immutable
data class LibraryTitleZoomSourceHostGeometry(
    val payload: LibraryTitleZoomSourcePayload,
    val titleRectInHost: Rect,
    val iconRectInHost: Rect?,
    val rowRectInHost: Rect,
    val topChromeBottomInHostPx: Float = 0f,
)

/** Destination page title geometry translated into the transition host's unscaled local space. */
@Immutable
data class LibraryTitleZoomTargetHostGeometry(
    val key: LibraryTitleZoomKey,
    val label: String,
    val titleRectInHost: Rect,
    val textStyle: TextStyle,
    val textColor: Color,
    val isInlineTopBarTitle: Boolean = false,
)

/**
 * Complete per-frame visual choreography computed by [LibraryTitleZoomMath.computeFrame].
 * Read strictly inside `Modifier.graphicsLayer` / `drawBehind` lambdas so 120Hz flights incur
 * zero recomposition.
 */
@Immutable
data class LibraryTitleZoomFrame(
    val titleAnchorX: Float,
    val titleAnchorY: Float,
    val sourceTextScale: Float,
    val sourceTextAlpha: Float,
    val targetTextScale: Float,
    val targetTextAlpha: Float,
    val hasIcon: Boolean,
    val iconCenterX: Float,
    val iconCenterY: Float,
    val iconScale: Float,
    val iconAlpha: Float,
    val sourceRowAccessoryAlpha: Float,
    val parentUnderlayScale: Float,
    val parentUnderlayBlurDp: Float,
    val destinationCanvasAlpha: Float,
    val destinationContentAlpha: Float,
    val destinationContentScale: Float,
    val destinationContentTranslationY: Float,
    val destinationPivotYFraction: Float,
    val flyingTopClipPx: Float,
)

/**
 * Pure, stateless geometry and timing math for the Library sub-list title-anchored zoom
 * transition. All curves are bounded, NaN-safe, and C0-continuous across mid-flight reversals.
 */
object LibraryTitleZoomMath {
    const val OPEN_DAMPING_RATIO: Float = 0.90f
    const val OPEN_STIFFNESS: Float = 320f

    const val CLOSE_DAMPING_RATIO: Float = 0.96f
    const val CLOSE_STIFFNESS: Float = 350f

    const val VISIBILITY_THRESHOLD: Float = 0.003f

    const val REDUCE_MOTION_OPEN_MS: Int = 160
    const val REDUCE_MOTION_CLOSE_MS: Int = 150

    const val PARENT_UNDERLAY_MIN_SCALE: Float = 0.955f
    const val PARENT_UNDERLAY_MAX_BLUR_DP: Float = 5.5f

    const val DESTINATION_MIN_CONTENT_SCALE: Float = 0.93f
    const val DESTINATION_FOLLOW_FACTOR: Float = 0.32f
    const val DESTINATION_MAX_SHIFT_FRACTION: Float = 0.14f

    const val ICON_FADE_START: Float = 0.05f
    const val ICON_FADE_END: Float = 0.58f
    const val ICON_MAX_SCALE: Float = 1.12f
    const val ICON_GAP_FOLLOW_MAX_SCALE: Float = 1.08f

    const val ACCESSORY_FADE_END: Float = 0.24f

    const val SAME_TEXT_TARGET_FADE_END: Float = 0.24f
    const val SAME_TEXT_SOURCE_FADE_START: Float = 0.08f
    const val SAME_TEXT_SOURCE_FADE_END: Float = 0.42f

    const val DIFF_TEXT_SOURCE_FADE_END: Float = 0.44f
    const val DIFF_TEXT_TARGET_FADE_START: Float = 0.18f
    const val DIFF_TEXT_TARGET_FADE_END: Float = 0.62f

    const val OPEN_CANVAS_FADE_MIN_END: Float = 0.08f
    const val OPEN_CANVAS_FADE_MAX_END: Float = 0.24f
    const val CLOSE_CANVAS_FADE_START: Float = 0.0f
    const val CLOSE_CANVAS_FADE_MIN_END: Float = 0.065f
    const val CLOSE_CANVAS_FADE_MAX_END: Float = 0.24f

    const val OPEN_CONTENT_FADE_MIN_START: Float = 0.55f
    const val OPEN_CONTENT_FADE_MAX_START: Float = 0.84f
    const val OPEN_CONTENT_FADE_END: Float = 0.98f
    const val CLOSE_CONTENT_FADE_MIN_START: Float = 0.64f
    const val CLOSE_CONTENT_FADE_MAX_START: Float = 0.86f
    const val CLOSE_CONTENT_FADE_END: Float = 0.98f

    const val TOP_CLIP_UNCLIP_END: Float = 0.25f

    const val OFFSCREEN_DISSOLVE_BASE_MS: Int = 95

    /** Default horizontal start inset of `LibrarySubPageLargeTitle` (`20.dp`). */
    const val DEFAULT_TARGET_START_DP: Float = 20f

    /** Default top offset below status bar (`TopOffset 6dp + ControlRowHeight 44dp + 10dp`). */
    const val DEFAULT_TARGET_TOP_BELOW_STATUS_DP: Float = 60f

    /** Default large title line height (`41.sp` / `dp` approximation when fontScale == 1f). */
    const val DEFAULT_LARGE_TITLE_HEIGHT_DP: Float = 41f

    fun openSpringSpec(timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE): SpringSpec<Float> =
        SpringSpec(
            dampingRatio = OPEN_DAMPING_RATIO,
            stiffness = JellyTimeScale.effectiveSpringStiffness(
                baseStiffness = OPEN_STIFFNESS,
                timeScale = timeScale,
            ),
            visibilityThreshold = VISIBILITY_THRESHOLD,
        )

    fun closeSpringSpec(timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE): SpringSpec<Float> =
        SpringSpec(
            dampingRatio = CLOSE_DAMPING_RATIO,
            stiffness = JellyTimeScale.effectiveSpringStiffness(
                baseStiffness = CLOSE_STIFFNESS,
                timeScale = timeScale,
            ),
            visibilityThreshold = VISIBILITY_THRESHOLD,
        )

    fun reduceMotionTween(isClosing: Boolean, timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE) =
        tween<Float>(
            durationMillis = JellyTimeScale.scaleDurationMs(
                baseDurationMs = if (isClosing) REDUCE_MOTION_CLOSE_MS else REDUCE_MOTION_OPEN_MS,
                timeScale = timeScale,
                minMs = 40,
                maxMs = 1200,
            ),
        )

    fun offscreenDissolveDurationMs(timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE): Int =
        JellyTimeScale.scaleDurationMs(
            baseDurationMs = OFFSCREEN_DISSOLVE_BASE_MS,
            timeScale = timeScale,
            minMs = 60,
            maxMs = 420,
        )

    /**
     * Predicts the resting host-local bounding box of a Library sub-page large title before the
     * destination composable completes its first `onPlaced` pass (Frame-0 fallback).
     */
    fun predictDefaultTargetTitleRect(
        statusBarTopPx: Float,
        hostWidthPx: Float,
        densityPxPerDp: Float,
        fontScale: Float = 1f,
    ): Rect {
        val safeStatus = if (statusBarTopPx.isFinite()) statusBarTopPx.coerceAtLeast(0f) else 0f
        val safeWidth = if (hostWidthPx.isFinite()) hostWidthPx.coerceAtLeast(1f) else 1080f
        val safeDensity = if (densityPxPerDp.isFinite() && densityPxPerDp > 0f) densityPxPerDp else 1f
        val safeFontScale = if (fontScale.isFinite() && fontScale > 0.5f) fontScale.coerceIn(0.5f, 2.5f) else 1f
        val startPx = DEFAULT_TARGET_START_DP * safeDensity
        val topPx = safeStatus + DEFAULT_TARGET_TOP_BELOW_STATUS_DP * safeDensity
        val rightPx = (safeWidth - startPx).coerceAtLeast(startPx + 48f * safeDensity)
        val heightPx = DEFAULT_LARGE_TITLE_HEIGHT_DP * safeDensity * safeFontScale
        return Rect(
            left = startPx,
            top = topPx,
            right = rightPx,
            bottom = topPx + heightPx,
        )
    }

    /**
     * Symmetric fade curve for the originating row's trailing accessories (count, badge, chevron,
     * row subtitle): `1f` at rest (`expand = 0f`), cleanly `0f` once `expand >= ACCESSORY_FADE_END`.
     */
    fun sourceRowAccessoryAlpha(expandFraction: Float): Float {
        val f = safeFraction(expandFraction)
        return 1f - smoothStep((f / ACCESSORY_FADE_END).coerceIn(0f, 1f))
    }

    /**
     * Computes every visual property of the title-anchored Library zoom transition at
     * [expandFraction] (`0f` = collapsed on source row, `1f` = settled on destination sub-page).
     */
    fun computeFrame(
        expandFraction: Float,
        isClosing: Boolean,
        dissolveAlpha: Float = 1f,
        reduceMotion: Boolean = false,
        sourceTitleRect: Rect,
        sourceIconRect: Rect?,
        targetTitleRect: Rect,
        sourceFontSizeSp: Float,
        targetFontSizeSp: Float,
        hostHeightPx: Float,
        topChromeBottomInHostPx: Float = 0f,
        isSameLabel: Boolean = true,
    ): LibraryTitleZoomFrame {
        val f = safeFraction(expandFraction)
        val d = safeFraction(dissolveAlpha)
        val safeHostH = if (hostHeightPx.isFinite() && hostHeightPx > 1f) hostHeightPx else 2400f

        val srcLeft = finiteOrZero(sourceTitleRect.left)
        val srcCenterY = finiteOrZero(sourceTitleRect.center.y)
        val dstLeft = finiteOrZero(targetTitleRect.left)
        val dstCenterY = finiteOrZero(targetTitleRect.center.y)

        if (reduceMotion) {
            return LibraryTitleZoomFrame(
                titleAnchorX = dstLeft,
                titleAnchorY = dstCenterY,
                sourceTextScale = 1f,
                sourceTextAlpha = 0f,
                targetTextScale = 1f,
                targetTextAlpha = 0f,
                hasIcon = false,
                iconCenterX = 0f,
                iconCenterY = 0f,
                iconScale = 1f,
                iconAlpha = 0f,
                sourceRowAccessoryAlpha = 1f,
                parentUnderlayScale = 1f,
                parentUnderlayBlurDp = 0f,
                destinationCanvasAlpha = f * d,
                destinationContentAlpha = f * d,
                destinationContentScale = 1f,
                destinationContentTranslationY = 0f,
                destinationPivotYFraction = 0.15f,
                flyingTopClipPx = 0f,
            )
        }

        val anchorX = lerp(srcLeft, dstLeft, f)
        val anchorY = lerp(srcCenterY, dstCenterY, f)

        val safeSrcSp = if (sourceFontSizeSp.isFinite() && sourceFontSizeSp > 1f) sourceFontSizeSp else 19f
        val safeDstSp = if (targetFontSizeSp.isFinite() && targetFontSizeSp > 1f) targetFontSizeSp else 34f
        val sizeRatio = (safeSrcSp / safeDstSp).coerceIn(0.25f, 2.5f)

        val targetTextScale = lerp(sizeRatio, 1f, f)
        val sourceTextScale = lerp(1f, 1f / sizeRatio, f)

        val sourceTextAlpha: Float
        val targetTextAlpha: Float
        if (isSameLabel) {
            targetTextAlpha = smoothStep((f / SAME_TEXT_TARGET_FADE_END).coerceIn(0f, 1f)) * d
            sourceTextAlpha = (
                1f - smoothStep(
                    ((f - SAME_TEXT_SOURCE_FADE_START) / (SAME_TEXT_SOURCE_FADE_END - SAME_TEXT_SOURCE_FADE_START))
                        .coerceIn(0f, 1f),
                )
                ) * d
        } else {
            sourceTextAlpha = (1f - smoothStep((f / DIFF_TEXT_SOURCE_FADE_END).coerceIn(0f, 1f))) * d
            targetTextAlpha = smoothStep(
                ((f - DIFF_TEXT_TARGET_FADE_START) / (DIFF_TEXT_TARGET_FADE_END - DIFF_TEXT_TARGET_FADE_START))
                    .coerceIn(0f, 1f),
            ) * d
        }

        val hasIcon = sourceIconRect != null &&
            sourceIconRect.width.isFinite() &&
            sourceIconRect.height.isFinite() &&
            sourceIconRect.width > 0.5f &&
            sourceIconRect.height > 0.5f

        val iconCenterX: Float
        val iconCenterY: Float
        val iconScale: Float
        val iconAlpha: Float
        if (hasIcon) {
            val relX = finiteOrZero(sourceIconRect.center.x) - srcLeft
            val relY = finiteOrZero(sourceIconRect.center.y) - srcCenterY
            val iconMotionT = smoothStep((f / ICON_FADE_END).coerceIn(0f, 1f))
            iconScale = lerp(1f, ICON_MAX_SCALE, iconMotionT)
            val gapFollow = lerp(1f, ICON_GAP_FOLLOW_MAX_SCALE, iconMotionT)
            iconCenterX = anchorX + relX * gapFollow
            iconCenterY = anchorY + relY * gapFollow
            iconAlpha = (
                1f - smoothStep(
                    ((f - ICON_FADE_START) / (ICON_FADE_END - ICON_FADE_START)).coerceIn(0f, 1f),
                )
                ) * d
        } else {
            iconCenterX = 0f
            iconCenterY = 0f
            iconScale = 1f
            iconAlpha = 0f
        }

        val accessoryAlpha = sourceRowAccessoryAlpha(f)
        val underlayFactor = f * d
        val parentScale = lerp(1f, PARENT_UNDERLAY_MIN_SCALE, underlayFactor)
        val parentBlurDp = PARENT_UNDERLAY_MAX_BLUR_DP * underlayFactor

        val verticalTravelPx = kotlin.math.abs(dstCenterY - srcCenterY).coerceAtLeast(1f)
        val sourceHeightPx = finiteOrZero(sourceTitleRect.height).coerceAtLeast(0f)
        val targetHeightPx = finiteOrZero(targetTitleRect.height).coerceAtLeast(0f)
        val sourceClearancePx = maxOf(sourceHeightPx * 0.9f, 44f)
        val targetClearancePx = maxOf(targetHeightPx * 0.9f, 64f)

        val openCanvasEnd = (sourceClearancePx / verticalTravelPx)
            .coerceIn(OPEN_CANVAS_FADE_MIN_END, OPEN_CANVAS_FADE_MAX_END)
        val closeCanvasEnd = (sourceClearancePx / verticalTravelPx)
            .coerceIn(CLOSE_CANVAS_FADE_MIN_END, CLOSE_CANVAS_FADE_MAX_END)
        val openContentStart = (1f - targetClearancePx / verticalTravelPx)
            .coerceIn(OPEN_CONTENT_FADE_MIN_START, OPEN_CONTENT_FADE_MAX_START)
        val closeContentStart = (1f - targetClearancePx / verticalTravelPx)
            .coerceIn(CLOSE_CONTENT_FADE_MIN_START, CLOSE_CONTENT_FADE_MAX_START)

        val canvasAlpha = if (!isClosing) {
            smoothStep((f / openCanvasEnd).coerceIn(0f, 1f)) * d
        } else {
            smoothStep(
                ((f - CLOSE_CANVAS_FADE_START) / (closeCanvasEnd - CLOSE_CANVAS_FADE_START))
                    .coerceIn(0f, 1f),
            ) * d
        }

        val contentAlpha = if (!isClosing) {
            smoothStep(
                ((f - openContentStart) / (OPEN_CONTENT_FADE_END - openContentStart))
                    .coerceIn(0f, 1f),
            ) * d
        } else {
            smoothStep(
                ((f - closeContentStart) / (CLOSE_CONTENT_FADE_END - closeContentStart))
                    .coerceIn(0f, 1f),
            ) * d
        }

        val contentScale = lerp(DESTINATION_MIN_CONTENT_SCALE, 1f, f)
        val maxShiftPx = (safeHostH * DESTINATION_MAX_SHIFT_FRACTION).coerceIn(48f, 220f)
        val deltaY = (srcCenterY - dstCenterY).coerceIn(-maxShiftPx, maxShiftPx)
        val contentTranslationY = deltaY * DESTINATION_FOLLOW_FACTOR * (1f - f)
        val pivotYFraction = (dstCenterY / safeHostH).coerceIn(0.05f, 0.50f)

        val safeTopChrome = if (topChromeBottomInHostPx.isFinite()) {
            topChromeBottomInHostPx.coerceAtLeast(0f)
        } else {
            0f
        }
        val sourceTop = finiteOrZero(sourceTitleRect.top)
        val flyingTopClipPx = if (safeTopChrome > 0f && sourceTop < safeTopChrome) {
            val clipT = 1f - smoothStep((f / TOP_CLIP_UNCLIP_END).coerceIn(0f, 1f))
            safeTopChrome * clipT
        } else {
            0f
        }

        return LibraryTitleZoomFrame(
            titleAnchorX = anchorX,
            titleAnchorY = anchorY,
            sourceTextScale = sourceTextScale,
            sourceTextAlpha = sourceTextAlpha,
            targetTextScale = targetTextScale,
            targetTextAlpha = targetTextAlpha,
            hasIcon = hasIcon,
            iconCenterX = iconCenterX,
            iconCenterY = iconCenterY,
            iconScale = iconScale,
            iconAlpha = iconAlpha,
            sourceRowAccessoryAlpha = accessoryAlpha,
            parentUnderlayScale = parentScale,
            parentUnderlayBlurDp = parentBlurDp,
            destinationCanvasAlpha = canvasAlpha,
            destinationContentAlpha = contentAlpha,
            destinationContentScale = contentScale,
            destinationContentTranslationY = contentTranslationY,
            destinationPivotYFraction = pivotYFraction,
            flyingTopClipPx = flyingTopClipPx,
        )
    }

    internal fun safeFraction(raw: Float): Float =
        if (raw.isNaN()) 0f else raw.coerceIn(0f, 1f)

    private fun finiteOrZero(value: Float): Float =
        if (value.isFinite()) value else 0f

    private fun lerp(start: Float, stop: Float, fraction: Float): Float =
        start + (stop - start) * fraction

    internal fun smoothStep(fraction: Float): Float {
        val t = fraction.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

internal fun TextStyle.resolvedFontSizeSp(fallbackSp: Float): Float {
    val raw = fontSize.value
    return if (fontSize.isSp && raw.isFinite() && raw > 1f) raw else fallbackSp
}

internal fun TextStyle.resolvedFontWeight(): FontWeight = fontWeight ?: FontWeight.Normal
