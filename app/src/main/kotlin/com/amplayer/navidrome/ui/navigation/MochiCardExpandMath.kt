package com.amplayer.navidrome.ui.navigation

import androidx.activity.BackEventCompat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import ui.feice.mochi.anim.MochiMotionTokens
import ui.feice.mochi.anim.MochiSprings
import ui.feice.mochi.navigation.MochiNavSpec
import ui.feice.mochi.navigation.MochiScreenCorners

/**
 * Pure stateless geometry and choreography equations matching `third-party/mochi-compose`
 * `NavGeometry` wide-card ("card expand") behavior with edge-to-edge row corner support.
 */
object MochiCardExpandMath {
    const val WIDE_SOURCE_RATIO_THRESHOLD: Float = 0.6f
    const val WIDE_PAGE_FADE_FROM: Float = 0.15f
    const val WIDE_PAGE_FADE_TO: Float = 0.60f
    const val WIDE_CARD_SHOW_WITHIN: Float = 0.14f
    const val NARROW_CARD_FADE_FROM: Float = 0.04f
    const val NARROW_CARD_FADE_TO: Float = 0.38f
    const val NARROW_PAGE_FADE_FROM: Float = 0.12f
    const val NARROW_PAGE_FADE_TO: Float = 0.50f
    const val CLOSE_COVER_TO: Float = 0.50f
    const val WIDE_CLOSE_NO_SHARED_COVER_FROM: Float = 0.60f
    const val WIDE_CLOSE_NO_SHARED_COVER_TO: Float = 0.14f
    const val CLOSE_CARD_FROM: Float = 0.45f
    const val OCCLUDER_FADE_TO: Float = 0.50f
    const val SHARED_CROSSFADE_FROM: Float = 0.30f
    const val SHARED_CROSSFADE_TO: Float = 0.70f
    const val PREDICTIVE_FALLBACK_CORNER_DP: Float = 28f
    const val PREDICTIVE_BACK_SCALE: Float = 0.86f
    const val PREDICTIVE_DRIFT_X_FRACTION: Float = 0.03f
    const val PREDICTIVE_MAX_DY_FRACTION: Float = 0.04f
    const val SOURCE_SCRIM_LIGHT_ALPHA: Float = 0.36f
    const val SOURCE_SCRIM_DARK_ALPHA: Float = 0.60f
    const val DEFAULT_TARGET_START_DP: Float = 20f
    const val DEFAULT_TARGET_TOP_BELOW_STATUS_DP: Float = 60f
    const val DEFAULT_LARGE_TITLE_HEIGHT_DP: Float = 41f
    const val REDUCE_MOTION_OPEN_MS: Int = 160
    const val REDUCE_MOTION_CLOSE_MS: Int = 150
    const val OFFSCREEN_DISSOLVE_MS: Int = 95

    fun isWideSource(sourceWidthPx: Float, hostWidthPx: Float): Boolean =
        hostWidthPx > 1f && sourceWidthPx.isFinite() && (sourceWidthPx / hostWidthPx) > WIDE_SOURCE_RATIO_THRESHOLD

    fun underDimFactor(progress: Float, back: Float): Float {
        val p = safeUnit(progress)
        val b = safeUnit(back)
        return (p * (1f - b) + 0.5f * b).coerceIn(0f, 1f)
    }

    fun sourceScrimMaxAlpha(isDarkTheme: Boolean): Float =
        if (isDarkTheme) SOURCE_SCRIM_DARK_ALPHA else SOURCE_SCRIM_LIGHT_ALPHA

    fun wideCardAlpha(rect: Rect, sourceRect: Rect, fullHeight: Float): Float {
        val span = (fullHeight - sourceRect.height).coerceAtLeast(1f)
        val ratio = ((rect.height - sourceRect.height) / span).coerceIn(0f, 1f)
        return 1f - smoothstep(0f, WIDE_CARD_SHOW_WITHIN, ratio)
    }

    fun openCoverAlpha(progress: Float, isWide: Boolean): Float {
        val p = safeUnit(progress)
        return if (isWide) {
            1f - smoothstep(WIDE_PAGE_FADE_FROM, WIDE_PAGE_FADE_TO, p)
        } else {
            1f - smoothstep(NARROW_PAGE_FADE_FROM, NARROW_PAGE_FADE_TO, p)
        }
    }

    fun closeCoverAlpha(fadeClock: Float): Float =
        smoothstep(0f, CLOSE_COVER_TO, safeUnit(fadeClock))

    /**
     * Deferred close cover curve for wide cards without an active shared flight (e.g., ArtistDetail,
     * Downloads): keeps the receding page visible while peeling off screen edges, then dissolves
     * into the card surface before [wideCardAlpha] restores the crisp source row.
     */
    fun closeCoverAlphaWithoutShared(progress: Float): Float =
        1f - smoothstep(WIDE_CLOSE_NO_SHARED_COVER_TO, WIDE_CLOSE_NO_SHARED_COVER_FROM, safeUnit(progress))

    fun openNarrowCardAlpha(progress: Float): Float =
        1f - smoothstep(NARROW_CARD_FADE_FROM, NARROW_CARD_FADE_TO, safeUnit(progress))

    fun closeNarrowCardAlpha(fadeClock: Float): Float =
        smoothstep(CLOSE_CARD_FROM, 1f, safeUnit(fadeClock))

    fun occluderAlpha(progress: Float, fadeClock: Float, fadeClosing: Boolean, fromOccluder: Float): Float {
        val t = safeUnit(fadeClock)
        return if (fadeClosing) {
            lerp(safeUnit(fromOccluder), 1f, smoothstep(0f, 1f, t))
        } else {
            val target = 1f - smoothstep(0f, OCCLUDER_FADE_TO, safeUnit(progress))
            lerp(safeUnit(fromOccluder), target, t)
        }
    }

    fun gestureRect(
        base: Rect,
        hostSize: Size,
        back: Float,
        backEdge: Int,
        backDy: Float,
        backScale: Float = PREDICTIVE_BACK_SCALE,
    ): Rect {
        val g = safeUnit(back)
        if (g <= 0.0001f) return base
        val sc = lerp(1f, backScale.coerceIn(0.6f, 1f), g)
        val dir = if (backEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
        val maxDy = hostSize.height * PREDICTIVE_MAX_DY_FRACTION
        val safeDy = if (backDy.isFinite()) backDy else 0f
        val dy = (safeDy * 0.1f).coerceIn(-maxDy, maxDy) * (g * 4f).coerceAtMost(1f)
        val center = base.center + Offset(dir * hostSize.width * PREDICTIVE_DRIFT_X_FRACTION * g, dy)
        val half = Offset(base.width * sc * 0.5f, base.height * sc * 0.5f)
        return Rect(center - half, center + half)
    }

    /**
     * Blends source corner radius to screen physical corners using both width and height ratios
     * so edge-to-edge full-width rows (widthRatio near 1) still smoothly morph corners to screen edges.
     */
    fun cornerBlendWeight(
        sourceRect: Rect,
        currentRect: Rect,
        hostSize: Size,
    ): Float {
        val hostW = hostSize.width.coerceAtLeast(1f)
        val hostH = hostSize.height.coerceAtLeast(1f)
        val widthSpan = 1f - (sourceRect.width / hostW)
        val heightSpan = 1f - (sourceRect.height / hostH)
        val widthT = if (widthSpan > 0.05f) {
            ((currentRect.width / hostW - sourceRect.width / hostW) / widthSpan).coerceIn(0f, 1f)
        } else {
            0f
        }
        val heightT = if (heightSpan > 0.05f) {
            ((currentRect.height / hostH - sourceRect.height / hostH) / heightSpan).coerceIn(0f, 1f)
        } else {
            1f
        }
        val spanT = if (widthSpan > 0.05f) maxOf(widthT, heightT) else heightT
        return smoothstep(0f, 0.5f, spanT)
    }

    fun computeFrame(
        progress: Float,
        move: Float,
        fadeClock: Float,
        fadeClosing: Boolean,
        fadeFromCover: Float,
        fadeFromCard: Float,
        fadeFromOccluder: Float,
        back: Float,
        backEdge: Int,
        backDy: Float,
        dissolveAlpha: Float,
        hostSize: Size,
        sourceRect: Rect?,
        sourceCornerPx: Float,
        sourceColor: Color,
        destinationBgColor: Color,
        screenCorners: MochiScreenCorners,
        predictiveFallbackCornerPx: Float,
        isDarkTheme: Boolean,
        spec: MochiNavSpec? = null,
        hasActiveSharedFlight: Boolean = true,
    ): MochiCardExpandFrame {
        val pRaw = if (progress.isFinite()) progress else 0f
        val p = pRaw.coerceIn(0f, 1f)
        val m = if (move.isFinite()) move else p
        val d = safeUnit(dissolveAlpha)
        val b = safeUnit(back)
        val full = Rect(Offset.Zero, hostSize)
        val safeW = hostSize.width.coerceAtLeast(1f)
        val safeH = hostSize.height.coerceAtLeast(1f)

        val containerAlpha: Float
        val baseRect: Rect
        if (sourceRect != null && sourceRect.width > 1f && sourceRect.height > 1f) {
            containerAlpha = d
            val w = lerp(sourceRect.width, safeW, pRaw).coerceAtLeast(1f)
            val h = lerp(sourceRect.height, safeH, pRaw).coerceAtLeast(1f)
            val cx = lerp(sourceRect.center.x, full.center.x, m)
            val cy = lerp(sourceRect.center.y, full.center.y, m)
            baseRect = Rect(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
        } else {
            containerAlpha = p * d
            val k = lerp(0.84f, 1f, pRaw).coerceAtLeast(0.5f)
            val hw = safeW * k * 0.5f
            val hh = safeH * k * 0.5f
            baseRect = Rect(full.center.x - hw, full.center.y - hh, full.center.x + hw, full.center.y + hh)
        }

        val rect = gestureRect(
            base = baseRect,
            hostSize = hostSize,
            back = b,
            backEdge = backEdge,
            backDy = backDy,
            backScale = spec?.backScale ?: PREDICTIVE_BACK_SCALE,
        )

        val effectiveCorners = if (b > 0.001f &&
            screenCorners.topLeft <= 0.5f &&
            screenCorners.topRight <= 0.5f &&
            screenCorners.bottomRight <= 0.5f &&
            screenCorners.bottomLeft <= 0.5f
        ) {
            val r = predictiveFallbackCornerPx * smoothstep(0f, 0.35f, b)
            MochiScreenCorners(r, r, r, r)
        } else {
            screenCorners
        }

        val sr = if (sourceCornerPx.isFinite()) sourceCornerPx.coerceAtLeast(0f) else 0f
        val cornerT = if (sourceRect != null) cornerBlendWeight(sourceRect, rect, hostSize) else 1f
        val outline = MochiCardExpandOutline(
            rect = rect,
            tl = lerp(sr, effectiveCorners.topLeft, cornerT),
            tr = lerp(sr, effectiveCorners.topRight, cornerT),
            br = lerp(sr, effectiveCorners.bottomRight, cornerT),
            bl = lerp(sr, effectiveCorners.bottomLeft, cornerT),
        )

        val isWide = sourceRect != null && isWideSource(sourceRect.width, safeW)
        val tFade = safeUnit(fadeClock)
        val coverAlpha = if (sourceRect != null) {
            if (fadeClosing) {
                if (isWide && !hasActiveSharedFlight) {
                    lerp(safeUnit(fadeFromCover), closeCoverAlphaWithoutShared(p), tFade)
                } else {
                    lerp(safeUnit(fadeFromCover), 1f, closeCoverAlpha(tFade))
                }
            } else {
                lerp(safeUnit(fadeFromCover), openCoverAlpha(p, isWide), tFade)
            }
        } else {
            0f
        }

        val cardAlpha = when {
            sourceRect == null -> 0f
            isWide -> wideCardAlpha(rect, sourceRect, safeH)
            fadeClosing -> lerp(safeUnit(fadeFromCard), 1f, closeNarrowCardAlpha(tFade))
            else -> lerp(safeUnit(fadeFromCard), openNarrowCardAlpha(p), tFade)
        }

        val blendedCoverColor = androidx.compose.ui.graphics.lerp(
            sourceColor,
            destinationBgColor,
            smoothstep(0f, 0.45f, p),
        )

        val maxScrim = spec?.sourceScrim?.alpha ?: sourceScrimMaxAlpha(isDarkTheme)
        val underScrimAlpha = maxScrim * underDimFactor(p, b) * d
        val sharedT = 1f - (1f - p) * (1f - p)
        val sharedMix = smoothstep(SHARED_CROSSFADE_FROM, SHARED_CROSSFADE_TO, sharedT)
        val pageScale = (rect.width / safeW).coerceIn(0.5f, 1.05f)
        val occAlpha = occluderAlpha(p, tFade, fadeClosing, fadeFromOccluder) * d

        return MochiCardExpandFrame(
            rect = rect,
            outline = outline,
            pageScale = pageScale,
            containerAlpha = containerAlpha,
            coverAlpha = coverAlpha,
            coverColor = blendedCoverColor,
            wideCardAlpha = cardAlpha,
            underScrimAlpha = underScrimAlpha,
            sharedFlightT = sharedT,
            sharedCrossfadeMix = sharedMix,
            occluderAlpha = occAlpha,
        )
    }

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
        return Rect(startPx, topPx, rightPx, topPx + heightPx)
    }

    fun sizeSpringSpec(slowMotionFactor: Float = 1f): SpringSpec<Float> {
        val base = MochiSprings.smooth<Float>(durationMillis = 300, visibilityThreshold = 0.0005f)
        return SpringSpec(
            dampingRatio = base.dampingRatio,
            stiffness = scaledStiffness(base.stiffness, slowMotionFactor),
            visibilityThreshold = base.visibilityThreshold ?: 0.0005f,
        )
    }

    fun moveSpringSpec(slowMotionFactor: Float = 1f): SpringSpec<Float> {
        val base = MochiSprings.snappy<Float>(durationMillis = 300, visibilityThreshold = 0.0005f)
        return SpringSpec(
            dampingRatio = base.dampingRatio,
            stiffness = scaledStiffness(base.stiffness, slowMotionFactor),
            visibilityThreshold = base.visibilityThreshold ?: 0.0005f,
        )
    }

    fun fadeClockSpec(slowMotionFactor: Float = 1f): AnimationSpec<Float> {
        val safe = if (slowMotionFactor.isFinite()) slowMotionFactor.coerceIn(0.1f, 4f) else 1f
        if (abs(safe - 1f) < 0.01f) return MochiMotionTokens.Fade
        val ms = (150f / safe).toInt().coerceIn(50, 1200)
        return tween(durationMillis = ms, easing = FastOutSlowInEasing)
    }

    internal fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    internal fun lerp(start: Float, stop: Float, fraction: Float): Float =
        start + (stop - start) * fraction

    private fun safeUnit(raw: Float): Float =
        if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0f
}

/**
 * Waits for first-frame settle before starting a fresh card-expand animation so cold list
 * composition/measure never consumes the opening spring frames (capped at 40ms).
 */
internal suspend fun awaitMochiCardFrameSettle(framePeriodNanos: Long) {
    if ((coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) <= 0f) return
    val steadyNanos = maxOf(framePeriodNanos * 2L, 24_000_000L)
    val maxWaitNanos = 40_000_000L
    val start = withFrameNanos { it }
    var last = start
    var frames = 0
    while (true) {
        val now = withFrameNanos { it }
        frames++
        val dt = now - last
        last = now
        if (frames >= 1 && (dt <= steadyNanos || now - start >= maxWaitNanos)) return
    }
}

/**
 * Frame-clamped steady spring driver mirroring Mochi's `animateToSteady`: caps each vsync step
 * to `2 * framePeriodNanos` so a cold shader compile slows that frame instead of skipping mid-flight.
 */
internal suspend fun Animatable<Float, AnimationVector1D>.animateMochiSteady(
    target: Float,
    spec: AnimationSpec<Float>,
    initialVelocity: Float,
    framePeriodNanos: Long,
    onVelocity: (Float) -> Unit,
) {
    if (!value.isFinite() || !target.isFinite()) {
        if (target.isFinite()) snapTo(target)
        onVelocity(0f)
        return
    }
    val safeVel = if (initialVelocity.isFinite()) initialVelocity else 0f
    val scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    if (scale <= 0f || (value == target && safeVel == 0f)) {
        snapTo(target)
        onVelocity(0f)
        return
    }
    val anim = TargetBasedAnimation(spec, Float.VectorConverter, value, target, safeVel)
    val maxStepNanos = framePeriodNanos.coerceIn(4_000_000L, 33_333_334L) * 2L
    var playNanos = 0L
    var last = withFrameNanos { it }
    while (true) {
        val curScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        if (curScale <= 0f) {
            snapTo(target)
            onVelocity(0f)
            return
        }
        val now = withFrameNanos { it }
        val step = (now - last).coerceIn(0L, maxStepNanos)
        playNanos += if (curScale == 1f) step else (step / curScale).toLong()
        last = now
        if (anim.isFinishedFromNanos(playNanos)) {
            snapTo(target)
            onVelocity(0f)
            return
        }
        val next = anim.getValueFromNanos(playNanos)
        if (!next.isFinite()) {
            snapTo(target)
            onVelocity(0f)
            return
        }
        snapTo(next)
        val vel = anim.getVelocityVectorFromNanos(playNanos).value
        onVelocity(if (vel.isFinite()) vel else 0f)
    }
}

/** Reads the display refresh period in nanoseconds (defaults to 60Hz when unavailable). */
@Composable
internal fun rememberMochiCardFramePeriodNanos(): Long {
    val view = LocalView.current
    return remember(view) {
        val hz = view.display?.refreshRate?.takeIf { it.isFinite() && it >= 30f } ?: 60f
        (1_000_000_000L / hz).toLong()
    }
}
