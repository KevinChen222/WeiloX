package com.amplayer.navidrome.ui.artwork

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.os.Build
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkTopBorderDetector
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.liquidglass.optics.BackdropLayerRecordingScope
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import kotlin.math.abs
import kotlin.math.roundToInt

/** Reduced `192px` capture cap (4.0x fewer pixels than `384px`) for confirmed close-morph readbacks. */
internal const val CLOSE_MORPH_FROZEN_FRAME_MAX_DIM_PX: Int = 192

/** Selects `384px` for interactive drag/rebound captures and `192px` for confirmed close captures. */
internal fun resolveAlbumDetailTransitionCaptureMaxDimPx(forDragging: Boolean): Int =
    if (forDragging) MORPH_FROZEN_FRAME_MAX_DIM_PX else CLOSE_MORPH_FROZEN_FRAME_MAX_DIM_PX

/** Selects `192px` when entering confirmed `CLOSING` without drag, keeping `384px` for drag/preemption. */
internal fun resolveAlbumDetailSyncFreezeCaptureMaxDimPx(enteringClosing: Boolean, isDragging: Boolean): Int =
    if (enteringClosing && !isDragging) CLOSE_MORPH_FROZEN_FRAME_MAX_DIM_PX else MORPH_FROZEN_FRAME_MAX_DIM_PX

internal data class FeatheredStageRenderMode(
    val directOpaque: Boolean, val textureOpaque: Boolean, val attachAgslEffect: Boolean,
    val useSaveLayerDstIn: Boolean, val paintInverseFeatherOverlay: Boolean,
)

internal fun resolveFeatheredStageRenderMode(
    directOpaqueBackingArgb: Int?, renderEffectEnabled: Boolean, featherBottomFraction: Float, supportsAgsl: Boolean,
): FeatheredStageRenderMode {
    val hasFeather = featherBottomFraction.isFinite() && featherBottomFraction > 0.005f
    if (directOpaqueBackingArgb != null) return FeatheredStageRenderMode(true, true, false, false, hasFeather)
    val agsl = supportsAgsl && renderEffectEnabled && hasFeather
    return FeatheredStageRenderMode(false, false, agsl, hasFeather && !agsl, false)
}

internal fun shouldRebuildInverseFeatherShader(
    cachedHeight: Int, cachedFraction: Float, cachedBackingArgb: Int?,
    viewHeight: Int, featherBottomFraction: Float, backingArgb: Int,
): Boolean = cachedHeight != viewHeight || abs(cachedFraction - featherBottomFraction) >= 0.001f || cachedBackingArgb != backingArgb

internal fun shouldSkipLiveTextureDrawForBackdropRecording(
    isRecordingBackdrop: Boolean, directOpaqueBackingArgb: Int?,
): Boolean = isRecordingBackdrop && directOpaqueBackingArgb != null

/** Lightweight direct handle to the mounted [FeatheredAnimatedArtworkView] for zero-traversal live readback. */
internal class FeatheredArtworkStageHandle {
    private var hostView: FeatheredAnimatedArtworkView? = null
    private var committedLiveFrameState by mutableStateOf(false)
    var backdropStaticFallbackBitmap: ImageBitmap? = null
    val hasCommittedLiveFrame: Boolean get() = committedLiveFrameState && hostView?.hasCommittedLiveFrame == true

    internal fun attach(view: FeatheredAnimatedArtworkView) {
        if (hostView !== view) { hostView?.setCommittedFrameListener(null); hostView = view }
        view.setCommittedFrameListener(::onCommittedLiveFrameChanged)
        onCommittedLiveFrameChanged(view.hasCommittedLiveFrame)
    }

    internal fun detach(view: FeatheredAnimatedArtworkView?) {
        if (view == null || hostView === view) {
            hostView?.setCommittedFrameListener(null); hostView = null; onCommittedLiveFrameChanged(false)
        }
    }

    internal fun onCommittedLiveFrameChanged(committed: Boolean) { if (committedLiveFrameState != committed) committedLiveFrameState = committed }
    fun captureLiveFrameBitmap(maxDimPx: Int): ImageBitmap? = hostView?.captureLiveFrameBitmap(maxDimPx)
}

/**
 * Hardware-composited single feathered stage holding both live `TextureView` (sized to the trimmed
 * center crop) and unfeathered [AnimatedArtworkFrozenOverlayView] inside `stageContentFrame`
 * (zero-FBO direct opaque inverse-feather for AlbumDetail; AGSL progressive bottom blur for NowPlaying).
 */
internal class FeatheredAnimatedArtworkView(context: Context) : FrameLayout(context) {
    private val textureView = TextureView(context).apply {
        isOpaque = false; layoutParams = LayoutParams(0, 0, Gravity.CENTER)
    }
    private val frozenOverlayView = AnimatedArtworkFrozenOverlayView(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER)
    }
    private val stageContentFrame = object : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // Measure against fixed stage bounds; a TextureView matrix can be lost under RenderEffect.
            val w = MeasureSpec.getSize(widthMeasureSpec); val h = MeasureSpec.getSize(heightMeasureSpec)
            val ratio = videoAspectRatio?.takeIf { it.isFinite() && it > 0.05f }
            val crop = AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(w, h, ratio, edgeMargins)
            val cropHeight = h * crop.scaleY
            val cropWidth = if (ratio != null) cropHeight * ratio else w * crop.scaleX
            val params = textureView.layoutParams
            params.width = cropWidth.roundToInt().coerceAtLeast(w)
            params.height = cropHeight.roundToInt().coerceAtLeast(h)
            textureView.translationX = (w - params.width) % 2 * 0.5f
            textureView.translationY = (h - params.height) % 2 * 0.5f + crop.translateYPx
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }.apply {
        clipChildren = true; clipToPadding = true; layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
    }

    private val dstInPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val inverseFeatherPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var activeSurface: Surface? = null; private var lastAttachedSurface: Surface? = null
    private var attachCallback: ((Surface) -> Unit)? = null; private var detachCallback: ((Surface?) -> Unit)? = null
    private var frameUpdatedCallback: (() -> Unit)? = null; private var committedFrameListener: ((Boolean) -> Unit)? = null
    private var mediaKey: String? = null; private var videoAspectRatio: Float? = null
    private var edgeMargins: VideoEdgeMargins = VideoEdgeMargins()
    private var featherBottomFraction: Float = DEFAULT_FEATHER_BOTTOM_FRACTION
    private var agslCombinedFeatherActive: Boolean = false; private var renderEffectEnabled: Boolean = true
    private var stageDrawSuppressed: Boolean = false
    private var cachedShaderHeight: Int = -1; private var cachedShaderFraction: Float = -1f
    private var cachedInverseHeight: Int = -1; private var cachedInverseFraction: Float = -1f
    private var cachedInverseBackingArgb: Int? = null
    private var cachedBlurWidth: Int = -1; private var cachedBlurHeight: Int = -1
    private var cachedBlurFraction: Float = -1f; private var cachedAgslFeatherFraction: Float = -1f

    /** When non-null (AlbumDetail), detaches AGSL `RenderEffect`, sets opaque `TextureView`, and paints a single-pass inverse feather. */
    var directOpaqueBackingArgb: Int? = null
        set(value) {
            if (field == value) return
            field = value
            val directOpaque = value != null
            if (textureView.isOpaque != directOpaque) textureView.isOpaque = directOpaque
            if (directOpaque) detachBottomProgressiveBlur()
            else { cachedInverseBackingArgb = null; if (width > 0 && height > 0) updateBottomProgressiveBlur(width, height) }
            invalidate()
        }

    @Volatile
    var hasCommittedLiveFrame: Boolean = false
        private set

    init {
        setWillNotDraw(false)
        clipChildren = true
        clipToPadding = true
        stageContentFrame.addView(textureView)
        stageContentFrame.addView(frozenOverlayView)
        addView(stageContentFrame)
        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                setHasCommittedLiveFrame(false); bindSurfaceTexture(st)
            }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                ensureSurfaceAttached()
            }
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                setHasCommittedLiveFrame(false); releaseBoundSurface(); return true
            }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                setHasCommittedLiveFrame(true); frameUpdatedCallback?.invoke()
            }
        }
    }

    internal fun setCommittedFrameListener(listener: ((Boolean) -> Unit)?) { committedFrameListener = listener }

    private fun setHasCommittedLiveFrame(committed: Boolean) {
        if (hasCommittedLiveFrame == committed) return
        hasCommittedLiveFrame = committed; committedFrameListener?.invoke(committed)
    }

    fun configure(
        videoAspectRatio: Float?, featherBottomFraction: Float,
        onAttachSurface: (Surface) -> Unit, onDetachSurface: (Surface?) -> Unit,
        edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
        onFrameUpdated: (() -> Unit)? = null, mediaKey: String? = null,
    ) {
        val mediaKeyChanged = this.mediaKey != mediaKey
        val attachFirstBound = this.attachCallback == null
        if (mediaKeyChanged) { this.mediaKey = mediaKey; setHasCommittedLiveFrame(false) }
        val ratioChanged = this.videoAspectRatio != videoAspectRatio || this.edgeMargins != edgeMargins
        val clampedFeather = featherBottomFraction.coerceIn(0f, 0.45f)
        val featherChanged = abs(this.featherBottomFraction - clampedFeather) > 0.001f
        this.videoAspectRatio = videoAspectRatio; this.edgeMargins = edgeMargins
        this.featherBottomFraction = clampedFeather; this.attachCallback = onAttachSurface
        this.detachCallback = onDetachSurface; this.frameUpdatedCallback = onFrameUpdated
        frozenOverlayView.configureTransform(videoAspectRatio = videoAspectRatio, edgeMargins = edgeMargins)
        if (ratioChanged) stageContentFrame.requestLayout()
        if (featherChanged) {
            cachedShaderHeight = -1; cachedInverseHeight = -1; cachedBlurHeight = -1; cachedAgslFeatherFraction = -1f
            updateBottomProgressiveBlur(width, height); invalidate()
        }
        val surface = activeSurface
        if (mediaKeyChanged || attachFirstBound || surface == null || !surface.isValid || lastAttachedSurface !== surface) ensureSurfaceAttached()
    }

    fun captureLiveFrameBitmap(maxDimPx: Int): ImageBitmap? {
        if (!hasCommittedLiveFrame || !textureView.isAvailable || textureView.width <= 0 || textureView.height <= 0) return null
        val (targetW, targetH) = computeFrozenFrameCaptureSize(textureView.width, textureView.height, videoAspectRatio, maxDimPx)
        val raw = try { textureView.getBitmap(targetW, targetH) } catch (_: Throwable) { null } ?: return null
        val bounded = try { downscaleFrozenBitmapIfNeeded(raw, targetW, targetH) } catch (_: Throwable) {
            if (!raw.isRecycled) raw.recycle(); return null
        }
        val hasOpaque = try {
            hasNonTransparentFramePixels(bounded.width, bounded.height) { x, y -> (bounded.getPixel(x, y) ushr 24) and 0xFF }
        } catch (_: Throwable) { false }
        if (!hasOpaque) { if (!bounded.isRecycled) bounded.recycle(); return null }
        return try { bounded.asImageBitmap() } catch (_: Throwable) { if (!bounded.isRecycled) bounded.recycle(); null }
    }

    fun setFrozenOverlayBitmap(bitmap: Bitmap?) { frozenOverlayView.setFrozenBitmap(bitmap) }

    fun setStageVisibility(liveVisible: Boolean, frozenOverlayAlpha: Float) {
        val effectiveLiveVisible = resolveEffectiveLiveTextureVisible(liveVisible, frozenOverlayView.hasValidBitmap())
        val targetTextureAlpha = if (effectiveLiveVisible) 1f else 0f
        if (textureView.alpha != targetTextureAlpha) textureView.alpha = targetTextureAlpha
        frozenOverlayView.setOverlayAlpha(frozenOverlayAlpha)
    }

    /** Detaches AGSL `RenderEffect` and optionally skips draw while Layer C owns the close frame. */
    fun setRenderEffectEnabled(enabled: Boolean, suppressDraw: Boolean = !enabled) {
        val effectChanged = renderEffectEnabled != enabled
        val drawChanged = stageDrawSuppressed != suppressDraw
        if (!effectChanged && !drawChanged) return
        renderEffectEnabled = enabled; stageDrawSuppressed = suppressDraw
        if (!enabled) detachBottomProgressiveBlur() else if (width > 0 && height > 0) updateBottomProgressiveBlur(width, height)
        if (drawChanged && !suppressDraw) invalidate()
    }

    /** Re-attaches an already-available [SurfaceTexture] if no valid [Surface] is currently bound. */
    fun ensureSurfaceAttached() {
        val st = textureView.surfaceTexture ?: return
        if (!textureView.isAvailable) return
        val existing = activeSurface
        if (existing != null && existing.isValid) { lastAttachedSurface = existing; attachCallback?.invoke(existing) }
        else bindSurfaceTexture(st)
    }

    fun releaseBoundSurface() {
        setHasCommittedLiveFrame(false)
        val old = activeSurface; activeSurface = null; lastAttachedSurface = null
        detachCallback?.invoke(old); old?.release()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cachedShaderHeight = -1; cachedInverseHeight = -1; cachedBlurHeight = -1
        if (w > 0 && h > 0) updateBottomProgressiveBlur(w, h)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (stageDrawSuppressed) return
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 1f || h <= 1f || featherBottomFraction <= 0.005f) { super.dispatchDraw(canvas); return }
        val backingArgb = directOpaqueBackingArgb
        if (backingArgb != null) { super.dispatchDraw(canvas); ensureInverseFeatherShader(height, backingArgb); canvas.drawRect(0f, h * (1f - featherBottomFraction), w, h, inverseFeatherPaint); return }
        if (agslCombinedFeatherActive) { super.dispatchDraw(canvas); return }
        ensureFeatherShader(height); val saveCount = canvas.saveLayer(0f, 0f, w, h, null)
        super.dispatchDraw(canvas); canvas.drawRect(0f, h * (1f - featherBottomFraction), w, h, dstInPaint); canvas.restoreToCount(saveCount)
    }

    private fun bindSurfaceTexture(surfaceTexture: SurfaceTexture) {
        val nextSurface = Surface(surfaceTexture); val previous = activeSurface
        activeSurface = nextSurface; lastAttachedSurface = nextSurface
        attachCallback?.invoke(nextSurface); if (previous != null && previous !== nextSurface) previous.release()
    }

    private fun ensureFeatherShader(viewHeight: Int) {
        if (cachedShaderHeight == viewHeight && abs(cachedShaderFraction - featherBottomFraction) < 0.001f) return
        cachedShaderHeight = viewHeight; cachedShaderFraction = featherBottomFraction; val h = viewHeight.toFloat()
        dstInPaint.shader = LinearGradient(0f, h * (1f - featherBottomFraction), 0f, h, FEATHER_STOP_COLORS, FEATHER_STOP_FRACTIONS, Shader.TileMode.CLAMP)
    }

    private fun ensureInverseFeatherShader(viewHeight: Int, backingArgb: Int) {
        if (!shouldRebuildInverseFeatherShader(cachedInverseHeight, cachedInverseFraction, cachedInverseBackingArgb, viewHeight, featherBottomFraction, backingArgb)) return
        cachedInverseHeight = viewHeight; cachedInverseFraction = featherBottomFraction; cachedInverseBackingArgb = backingArgb; val h = viewHeight.toFloat()
        inverseFeatherPaint.shader = LinearGradient(0f, h * (1f - featherBottomFraction), 0f, h, AnimatedArtworkEdgeSampler.buildInverseFeatherBackingStopColors(backingArgb), FEATHER_STOP_FRACTIONS, Shader.TileMode.CLAMP)
    }

    private fun detachBottomProgressiveBlur() {
        if (cachedBlurWidth != 0 || cachedBlurHeight != 0 || agslCombinedFeatherActive) {
            cachedBlurWidth = 0; cachedBlurHeight = 0; cachedBlurFraction = 0f; cachedAgslFeatherFraction = 0f; agslCombinedFeatherActive = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) stageContentFrame.setRenderEffect(null)
        }
    }

    private fun updateBottomProgressiveBlur(viewWidth: Int, viewHeight: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) { agslCombinedFeatherActive = false; return }
        if (directOpaqueBackingArgb != null || !renderEffectEnabled || viewWidth <= 1 || viewHeight <= 1 || featherBottomFraction <= 0.005f) { detachBottomProgressiveBlur(); return }
        val blurBandFraction = computeProgressiveBlurBandFraction(featherBottomFraction)
        if (cachedBlurWidth == viewWidth && cachedBlurHeight == viewHeight && abs(cachedBlurFraction - blurBandFraction) < 0.001f && abs(cachedAgslFeatherFraction - featherBottomFraction) < 0.001f) return
        cachedBlurWidth = viewWidth; cachedBlurHeight = viewHeight; cachedBlurFraction = blurBandFraction; cachedAgslFeatherFraction = featherBottomFraction
        val effect = buildCombinedBottomBlurAndFeatherEffect(viewWidth, viewHeight, featherBottomFraction, blurBandFraction, resources.displayMetrics.density)
        agslCombinedFeatherActive = effect != null; stageContentFrame.setRenderEffect(effect)
    }

    companion object {
        const val DEFAULT_FEATHER_BOTTOM_FRACTION: Float = AnimatedArtworkEdgeSampler.FEATHER_BOTTOM_FRACTION
        internal val FEATHER_STOP_FRACTIONS: FloatArray get() = AnimatedArtworkEdgeSampler.FEATHER_STOP_FRACTIONS
        internal val FEATHER_STOP_ALPHAS: FloatArray get() = AnimatedArtworkEdgeSampler.FEATHER_STOP_ALPHAS
        private val FEATHER_STOP_COLORS: IntArray = IntArray(AnimatedArtworkEdgeSampler.FEATHER_STOP_ALPHAS.size) { idx ->
            ((AnimatedArtworkEdgeSampler.FEATHER_STOP_ALPHAS[idx] * 255f + 0.5f).toInt().coerceIn(0, 255) shl 24) or 0x00FFFFFF
        }
        internal const val PROGRESSIVE_BLUR_BAND_RATIO: Float = 0.82f
        internal const val MAX_PROGRESSIVE_BLUR_BAND_FRACTION: Float = 0.24f

        internal fun computeProgressiveBlurBandFraction(featherBottomFraction: Float): Float =
            (featherBottomFraction.coerceIn(0f, 0.45f) * PROGRESSIVE_BLUR_BAND_RATIO).coerceAtMost(MAX_PROGRESSIVE_BLUR_BAND_FRACTION)

        /** Computes the texture's width and height relative to the untrimmed stage. */
        fun computeCenterCropScale(viewWidth: Int, viewHeight: Int, videoAspectRatio: Float?): Pair<Float, Float> =
            AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(viewWidth, viewHeight, videoAspectRatio).let { it.scaleX to it.scaleY }

        private val LIVE_FRAME_SAMPLE_FRACTIONS: FloatArray = floatArrayOf(0.20f, 0.50f, 0.80f)
        internal const val MIN_LIVE_FRAME_SAMPLE_ALPHA: Int = 8

        /** Multi-point alpha check rejecting empty transparent buffers returned by un-updated `TextureView`s. */
        internal fun hasNonTransparentFramePixels(width: Int, height: Int, alphaAt: (Int, Int) -> Int): Boolean {
            if (width <= 0 || height <= 0) return false
            val maxX = width - 1; val maxY = height - 1
            for (fy in LIVE_FRAME_SAMPLE_FRACTIONS) {
                val y = (fy * maxY).toInt().coerceIn(0, maxY)
                for (fx in LIVE_FRAME_SAMPLE_FRACTIONS) {
                    if (alphaAt((fx * maxX).toInt().coerceIn(0, maxX), y) >= MIN_LIVE_FRAME_SAMPLE_ALPHA) return true
                }
            }
            return false
        }
    }
}

internal data class FeatheredArtworkStageUpdateSnapshot<B>(
    val frozenBitmap: B?, val liveTextureVisible: Boolean, val frozenOverlayAlpha: Float,
    val renderEffectEnabled: Boolean, val stageDrawSuppressed: Boolean,
)

internal fun <B> resolveFeatheredArtworkStageUpdate(
    frozenBitmap: B?, isFrozenBitmapValid: (B) -> Boolean, requestedLiveVisible: Boolean,
    requestedFrozenOverlayAlpha: Float, renderEffectEnabled: Boolean, suppressDraw: Boolean = !renderEffectEnabled,
): FeatheredArtworkStageUpdateSnapshot<B> {
    val validBitmap = frozenBitmap?.takeIf(isFrozenBitmapValid)
    val clampedAlpha = if (requestedFrozenOverlayAlpha.isFinite()) requestedFrozenOverlayAlpha.coerceIn(0f, 1f) else 0f
    return FeatheredArtworkStageUpdateSnapshot(
        validBitmap, resolveEffectiveLiveTextureVisible(requestedLiveVisible, validBitmap != null),
        clampedAlpha, renderEffectEnabled, suppressDraw,
    )
}

private fun applyFeatheredArtworkViewBinding(
    view: FeatheredAnimatedArtworkView, hostRef: Array<FeatheredAnimatedArtworkView?>,
    stageHandle: FeatheredArtworkStageHandle?, runtime: AnimatedArtworkRuntime, owner: AnimatedArtworkOwner,
    videoAspectRatio: Float?, featherBottomFraction: Float, edgeMargins: VideoEdgeMargins,
    mediaKey: String?, androidFrozenBitmap: Bitmap?, renderEffectEnabled: Boolean, directOpaqueBackingArgb: Int?,
) {
    hostRef[0] = view; stageHandle?.attach(view); view.directOpaqueBackingArgb = directOpaqueBackingArgb
    view.configure(videoAspectRatio, featherBottomFraction, { runtime.videoPool.attachSurface(owner, it) }, { runtime.videoPool.detachSurface(owner, it) }, edgeMargins, { runtime.videoPool.notifySurfaceTextureUpdated(owner) }, mediaKey)
    view.setFrozenOverlayBitmap(androidFrozenBitmap); view.setRenderEffectEnabled(enabled = renderEffectEnabled, suppressDraw = !renderEffectEnabled)
}

private fun DrawScope.drawBackdropStaticArtworkFallback(
    fallbackBitmap: ImageBitmap?, backingArgb: Int, videoAspectRatio: Float?,
    edgeMargins: VideoEdgeMargins, featherBottomFraction: Float, alpha: Float,
) {
    if (alpha <= 0.001f || size.width <= 1f || size.height <= 1f) return
    val w = size.width; val h = size.height
    clipRect(0f, 0f, w, h) {
        val bmp = fallbackBitmap?.takeIf { it.width > 0 && it.height > 0 }
        if (bmp != null) {
            val ratio = videoAspectRatio?.takeIf { it.isFinite() && it > 0.1f } ?: (bmp.width.toFloat() / bmp.height.toFloat())
            val t = AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(w.roundToInt(), h.roundToInt(), ratio, edgeMargins)
            withTransform({
                if (t.translateYPx != 0f) translate(top = t.translateYPx)
                scale(t.scaleX, t.scaleY, Offset(w * 0.5f, h * 0.5f))
            }) { drawImage(image = bmp, dstSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1)), alpha = alpha) }
            val clampedFeather = featherBottomFraction.coerceIn(0f, 0.45f)
            if (clampedFeather > 0.005f) {
                val stopColors = AnimatedArtworkEdgeSampler.buildInverseFeatherBackingStopColors(backingArgb)
                val stops = Array(stopColors.size) { i -> AnimatedArtworkEdgeSampler.FEATHER_STOP_FRACTIONS[i] to Color(stopColors[i]) }
                val startY = h * (1f - clampedFeather)
                drawRect(brush = Brush.verticalGradient(colorStops = stops, startY = startY, endY = h), topLeft = Offset(0f, startY), size = Size(w, h - startY), alpha = alpha)
            }
        } else drawRect(color = Color(backingArgb), alpha = alpha)
    }
}

@Composable
internal fun AnimatedArtworkTextureLayer(
    runtime: AnimatedArtworkRuntime, owner: AnimatedArtworkOwner, videoAspectRatio: Float?,
    featherBottomFraction: Float, alphaProvider: () -> Float, modifier: Modifier = Modifier,
    edgeMargins: VideoEdgeMargins = VideoEdgeMargins(), frozenBitmap: ImageBitmap? = null,
    liveVisibleProvider: () -> Boolean = { true }, frozenOverlayAlphaProvider: () -> Float = { 0f },
    stageHandle: FeatheredArtworkStageHandle? = null, mediaKey: String? = null,
    renderEffectEnabled: Boolean = true, suppressDrawProvider: () -> Boolean = { false },
    directOpaqueBackingArgb: Int? = null,
) {
    val hostRef = remember { arrayOfNulls<FeatheredAnimatedArtworkView>(1) }
    val androidFrozenBitmap = remember(frozenBitmap) {
        frozenBitmap?.let { bmp -> runCatching { bmp.asAndroidBitmap() }.getOrNull()?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 } }
    }
    DisposableEffect(directOpaqueBackingArgb != null) {
        if (directOpaqueBackingArgb != null) {
            BackdropLayerRecordingScope.registerLiveTextureStage()
            onDispose { BackdropLayerRecordingScope.unregisterLiveTextureStage() }
        } else onDispose {}
    }
    DisposableEffect(runtime, owner, stageHandle) {
        onDispose {
            val host = hostRef[0]; stageHandle?.detach(host); host?.setFrozenOverlayBitmap(null); host?.releaseBoundSurface(); hostRef[0] = null
        }
    }
    val backdropInterceptModifier = if (directOpaqueBackingArgb != null) {
        Modifier.drawWithContent {
            if (shouldSkipLiveTextureDrawForBackdropRecording(BackdropLayerRecordingScope.isRecording, directOpaqueBackingArgb)) {
                if (!suppressDrawProvider() && renderEffectEnabled) {
                    drawBackdropStaticArtworkFallback(stageHandle?.backdropStaticFallbackBitmap ?: frozenBitmap, directOpaqueBackingArgb, videoAspectRatio, edgeMargins, featherBottomFraction, alphaProvider().coerceIn(0f, 1f))
                }
                return@drawWithContent
            }
            drawContent()
        }
    } else Modifier
    AndroidView(
        factory = { ctx ->
            FeatheredAnimatedArtworkView(ctx).also { view ->
                applyFeatheredArtworkViewBinding(view, hostRef, stageHandle, runtime, owner, videoAspectRatio, featherBottomFraction, edgeMargins, mediaKey, androidFrozenBitmap, renderEffectEnabled, directOpaqueBackingArgb)
                view.setStageVisibility(liveVisible = liveVisibleProvider(), frozenOverlayAlpha = frozenOverlayAlphaProvider())
            }
        },
        update = { view ->
            applyFeatheredArtworkViewBinding(view, hostRef, stageHandle, runtime, owner, videoAspectRatio, featherBottomFraction, edgeMargins, mediaKey, androidFrozenBitmap, renderEffectEnabled, directOpaqueBackingArgb)
            view.setStageVisibility(liveVisible = liveVisibleProvider(), frozenOverlayAlpha = frozenOverlayAlphaProvider())
        },
        modifier = modifier.then(backdropInterceptModifier).graphicsLayer { alpha = alphaProvider().coerceIn(0f, 1f) }.drawWithContent {
            val host = hostRef[0]
            if (suppressDrawProvider() || !renderEffectEnabled) { host?.setRenderEffectEnabled(enabled = false, suppressDraw = true); return@drawWithContent }
            host?.setRenderEffectEnabled(enabled = true, suppressDraw = false)
            host?.setStageVisibility(liveVisible = liveVisibleProvider(), frozenOverlayAlpha = frozenOverlayAlphaProvider())
            drawContent()
        },
    )
}

/**
 * Gentle long-span top protective scrim (`statusBars + 52.dp`) rendered ONLY on very bright covers
 * (`topLuminance > 0.78`, peak `<= 0.20`) with a soft hue-matched tint so dark and colorful artwork
 * stays completely transparent at the top edge.
 */
@Composable
internal fun AnimatedArtworkTopStatusBarScrim(
    topLuminance: Float, alphaProvider: () -> Float, modifier: Modifier = Modifier, tintColor: Color = Color(0xFF1F1F1F),
) {
    val peakAlpha = remember(topLuminance) { AnimatedArtworkEdgeSampler.computeTopStatusBarScrimPeakAlpha(topLuminance) }
    if (peakAlpha <= 0.001f) return
    val scrimHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 52.dp
    val stops = remember(peakAlpha, tintColor) {
        arrayOf(0.00f to tintColor.copy(alpha = peakAlpha), 0.35f to tintColor.copy(alpha = peakAlpha * 0.58f),
            0.72f to tintColor.copy(alpha = peakAlpha * 0.18f), 1.00f to Color.Transparent)
    }
    Canvas(modifier = modifier.fillMaxWidth().height(scrimHeight).graphicsLayer { alpha = alphaProvider().coerceIn(0f, 1f) }) {
        if (size.width <= 1f || size.height <= 1f) return@Canvas
        drawRect(brush = Brush.verticalGradient(colorStops = stops, startY = 0f, endY = size.height))
    }
}
