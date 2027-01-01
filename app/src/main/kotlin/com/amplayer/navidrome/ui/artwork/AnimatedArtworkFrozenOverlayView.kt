package com.amplayer.navidrome.ui.artwork

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.view.View
import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkTopBorderDetector
import com.amplayer.navidrome.core.designsystem.theme.TrimmedCenterCropTransform
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import kotlin.math.abs

internal const val OVERLAY_ALPHA_VISIBLE_EPSILON: Float = 0.001f
internal const val OVERLAY_ALPHA_INVALIDATE_EPSILON: Float = 0.002f

/**
 * Pure-Kotlin closed-form affine transform mapping bitmap pixels `(bx, by)` onto view coordinates
 * `(x', y')` identically to [FeatheredAnimatedArtworkView]'s `TextureView` center-crop `Matrix`.
 */
@Immutable
internal data class FrozenOverlayDrawTransform(
    val scaleX: Float,
    val scaleY: Float,
    val translateX: Float,
    val translateY: Float,
    val trim: TrimmedCenterCropTransform,
) {
    fun mapBitmapPoint(bx: Float, by: Float): Pair<Float, Float> =
        (bx * scaleX + translateX) to (by * scaleY + translateY)
}

/**
 * Computes the exact bitmap-to-view affine matrix equivalent to `TextureView`'s normalized buffer
 * stretch followed by [AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform].
 */
internal fun computeFrozenOverlayDrawTransform(
    viewWidth: Int,
    viewHeight: Int,
    bitmapWidth: Int,
    bitmapHeight: Int,
    videoAspectRatio: Float?,
    edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
): FrozenOverlayDrawTransform {
    if (viewWidth <= 0 || viewHeight <= 0 || bitmapWidth <= 0 || bitmapHeight <= 0) {
        return FrozenOverlayDrawTransform(1f, 1f, 0f, 0f, TrimmedCenterCropTransform(1f, 1f, 0f))
    }
    val effectiveRatio = videoAspectRatio?.takeIf { it.isFinite() && it > 0.05f }
        ?: (bitmapWidth.toFloat() / bitmapHeight.toFloat())
    val trim = AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(
        viewWidth = viewWidth,
        viewHeight = viewHeight,
        videoAspectRatio = effectiveRatio,
        margins = edgeMargins,
    )
    val w = viewWidth.toFloat()
    val h = viewHeight.toFloat()
    return FrozenOverlayDrawTransform(
        scaleX = (w / bitmapWidth.toFloat()) * trim.scaleX,
        scaleY = (h / bitmapHeight.toFloat()) * trim.scaleY,
        translateX = w * 0.5f * (1f - trim.scaleX),
        translateY = h * 0.5f * (1f - trim.scaleY) + trim.translateYPx,
        trim = trim,
    )
}

/**
 * Decides whether a change from [previousAlpha] to [nextAlpha] warrants invalidating
 * [AnimatedArtworkFrozenOverlayView] (skips sub-threshold jitter `<= 0.002f` while always honoring
 * visibility threshold crossings and settling cleanly onto `1f`).
 */
internal fun shouldInvalidateFrozenOverlayAlpha(previousAlpha: Float, nextAlpha: Float): Boolean {
    val prev = if (previousAlpha.isFinite()) previousAlpha.coerceIn(0f, 1f) else 0f
    val next = if (nextAlpha.isFinite()) nextAlpha.coerceIn(0f, 1f) else 0f
    val wasVisible = prev > OVERLAY_ALPHA_VISIBLE_EPSILON
    val nowVisible = next > OVERLAY_ALPHA_VISIBLE_EPSILON
    if (!wasVisible && !nowVisible) return false
    if (wasVisible != nowVisible) return true
    if (next >= 1f - 1e-6f && prev < 1f - 1e-6f) return true
    return abs(prev - next) > OVERLAY_ALPHA_INVALIDATE_EPSILON
}

/**
 * Effective alpha at feather mask value [featherAlpha] (`f(y)`) for the unified single-feather
 * stage where unfeathered frozen overlay (`alpha = d`) composites SrcOver live `TextureView`
 * inside `stageContentFrame` BEFORE the single `DST_IN` bottom feather and outer `stageAlpha`:
 * `((d + liveA * (1 - d)) * f(y) * stageAlpha)`.
 */
internal fun computeSingleFeatherStageEffectiveAlpha(
    featherAlpha: Float,
    liveVisible: Boolean,
    frozenOverlayAlpha: Float,
    stageAlpha: Float = 1f,
): Float {
    val f = if (featherAlpha.isFinite()) featherAlpha.coerceIn(0f, 1f) else 0f
    val s = if (stageAlpha.isFinite()) stageAlpha.coerceIn(0f, 1f) else 0f
    val d = if (frozenOverlayAlpha.isFinite()) frozenOverlayAlpha.coerceIn(0f, 1f) else 0f
    val liveA = if (liveVisible) 1f else 0f
    val preFeatherAlpha = (d + liveA * (1f - d)).coerceIn(0f, 1f)
    return (preFeatherAlpha * f * s).coerceIn(0f, 1f)
}

/**
 * Lightweight native [View] mounted directly above `TextureView` inside
 * [FeatheredAnimatedArtworkView]'s `stageContentFrame`. Draws an UNFEATHERED frozen/poster
 * [Bitmap] with the exact same trimmed center-crop [Matrix] as `TextureView` so both share one
 * AGSL bottom progressive blur pass and one `DST_IN` bottom feather pass (zero double-alpha flash,
 * zero per-frame allocations at 120Hz).
 */
internal class AnimatedArtworkFrozenOverlayView(
    context: Context,
) : View(context) {

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val drawMatrix = Matrix()

    private var frozenBitmap: Bitmap? = null
    private var videoAspectRatio: Float? = null
    private var edgeMargins: VideoEdgeMargins = VideoEdgeMargins()
    private var overlayAlpha: Float = 0f

    private var matrixDirty: Boolean = true
    private var cachedViewWidth: Int = -1
    private var cachedViewHeight: Int = -1
    private var cachedBitmapWidth: Int = -1
    private var cachedBitmapHeight: Int = -1

    init {
        setWillNotDraw(false)
    }

    fun setFrozenBitmap(bitmap: Bitmap?) {
        val sanitized = bitmap?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
        if (frozenBitmap === sanitized) return
        frozenBitmap = sanitized
        matrixDirty = true
        if (overlayAlpha > OVERLAY_ALPHA_VISIBLE_EPSILON) {
            invalidate()
        }
    }

    fun hasValidBitmap(): Boolean {
        val bmp = frozenBitmap ?: return false
        return !bmp.isRecycled && bmp.width > 0 && bmp.height > 0
    }

    fun configureTransform(videoAspectRatio: Float?, edgeMargins: VideoEdgeMargins) {
        if (this.videoAspectRatio == videoAspectRatio && this.edgeMargins == edgeMargins) return
        this.videoAspectRatio = videoAspectRatio
        this.edgeMargins = edgeMargins
        matrixDirty = true
        if (overlayAlpha > OVERLAY_ALPHA_VISIBLE_EPSILON && frozenBitmap != null) {
            invalidate()
        }
    }

    fun setOverlayAlpha(alpha: Float) {
        val clamped = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else 0f
        if (!shouldInvalidateFrozenOverlayAlpha(overlayAlpha, clamped)) {
            if (clamped <= OVERLAY_ALPHA_VISIBLE_EPSILON && overlayAlpha <= OVERLAY_ALPHA_VISIBLE_EPSILON) {
                overlayAlpha = clamped
            }
            return
        }
        overlayAlpha = clamped
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        matrixDirty = true
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = frozenBitmap ?: return
        if (overlayAlpha <= OVERLAY_ALPHA_VISIBLE_EPSILON || bmp.isRecycled) return
        val w = width
        val h = height
        if (w <= 0 || h <= 0 || bmp.width <= 0 || bmp.height <= 0) return
        val alphaByte = (overlayAlpha * 255f + 0.5f).toInt().coerceIn(0, 255)
        if (alphaByte <= 0) return
        ensureDrawMatrix(w, h, bmp.width, bmp.height)
        bitmapPaint.alpha = alphaByte
        canvas.drawBitmap(bmp, drawMatrix, bitmapPaint)
    }

    private fun ensureDrawMatrix(viewWidth: Int, viewHeight: Int, bitmapWidth: Int, bitmapHeight: Int) {
        if (!matrixDirty &&
            cachedViewWidth == viewWidth &&
            cachedViewHeight == viewHeight &&
            cachedBitmapWidth == bitmapWidth &&
            cachedBitmapHeight == bitmapHeight
        ) {
            return
        }
        cachedViewWidth = viewWidth
        cachedViewHeight = viewHeight
        cachedBitmapWidth = bitmapWidth
        cachedBitmapHeight = bitmapHeight
        matrixDirty = false
        val t = computeFrozenOverlayDrawTransform(
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            bitmapWidth = bitmapWidth,
            bitmapHeight = bitmapHeight,
            videoAspectRatio = videoAspectRatio,
            edgeMargins = edgeMargins,
        )
        drawMatrix.reset()
        drawMatrix.setScale(t.scaleX, t.scaleY)
        drawMatrix.postTranslate(t.translateX, t.translateY)
    }
}
