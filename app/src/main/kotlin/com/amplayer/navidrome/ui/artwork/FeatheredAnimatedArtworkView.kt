package com.amplayer.navidrome.ui.artwork

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkTopBorderDetector
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import kotlin.math.abs

/** Lightweight direct handle to the mounted [FeatheredAnimatedArtworkView] for zero-traversal live readback. */
internal class FeatheredArtworkStageHandle {
    private var hostView: FeatheredAnimatedArtworkView? = null
    private var committedLiveFrameState by mutableStateOf(false)

    val hasCommittedLiveFrame: Boolean
        get() = committedLiveFrameState && hostView?.hasCommittedLiveFrame == true

    internal fun attach(view: FeatheredAnimatedArtworkView) {
        if (hostView !== view) {
            hostView?.setCommittedFrameListener(null)
            hostView = view
        }
        view.setCommittedFrameListener(::onCommittedLiveFrameChanged)
        onCommittedLiveFrameChanged(view.hasCommittedLiveFrame)
    }

    internal fun detach(view: FeatheredAnimatedArtworkView?) {
        if (view == null || hostView === view) {
            hostView?.setCommittedFrameListener(null)
            hostView = null
            onCommittedLiveFrameChanged(false)
        }
    }

    internal fun onCommittedLiveFrameChanged(committed: Boolean) {
        if (committedLiveFrameState != committed) committedLiveFrameState = committed
    }

    fun captureLiveFrameBitmap(maxDimPx: Int): ImageBitmap? = hostView?.captureLiveFrameBitmap(maxDimPx)
}

/**
 * Hardware-composited single feathered stage holding both live `TextureView` and unfeathered
 * [AnimatedArtworkFrozenOverlayView] inside an internal `stageContentFrame`:
 * 1. Preserves aspect ratio via identical trimmed center-crop [Matrix] on both children.
 * 2. Applies a cached API 33+ AGSL progressive bottom blur on `stageContentFrame` (covering both
 *    live video and frozen overlay identically) followed by a SINGLE `DST_IN` bottom feather in
 *    [dispatchDraw] so frozen -> live dissolves have zero bottom-band double-alpha flash.
 * 3. Keeps `TextureView` mounted (`View.VISIBLE`, toggled via `alpha` only) and re-verifies
 *    surface validity on Compose updates so `SurfaceTexture` stays warm without recreation.
 */
internal class FeatheredAnimatedArtworkView(
    context: Context,
) : FrameLayout(context) {

    private val textureView = TextureView(context).apply {
        isOpaque = false
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER)
    }
    private val frozenOverlayView = AnimatedArtworkFrozenOverlayView(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER)
    }
    private val stageContentFrame = FrameLayout(context).apply {
        clipChildren = true
        clipToPadding = true
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
    }

    private val dstInPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private val transformMatrix = Matrix()

    private var activeSurface: Surface? = null
    private var attachCallback: ((Surface) -> Unit)? = null
    private var detachCallback: ((Surface?) -> Unit)? = null
    private var frameUpdatedCallback: (() -> Unit)? = null
    private var committedFrameListener: ((Boolean) -> Unit)? = null
    private var mediaKey: String? = null
    private var videoAspectRatio: Float? = null
    private var edgeMargins: VideoEdgeMargins = VideoEdgeMargins()
    private var featherBottomFraction: Float = DEFAULT_FEATHER_BOTTOM_FRACTION
    private var cachedShaderHeight: Int = -1
    private var cachedShaderFraction: Float = -1f
    private var cachedBlurWidth: Int = -1
    private var cachedBlurHeight: Int = -1
    private var cachedBlurFraction: Float = -1f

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
                setHasCommittedLiveFrame(false)
                bindSurfaceTexture(st)
                applyCenterCropTransform(width, height)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                applyCenterCropTransform(width, height)
                ensureSurfaceAttached()
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                setHasCommittedLiveFrame(false)
                releaseBoundSurface()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                setHasCommittedLiveFrame(true)
                frameUpdatedCallback?.invoke()
            }
        }
    }

    internal fun setCommittedFrameListener(listener: ((Boolean) -> Unit)?) {
        committedFrameListener = listener
    }

    private fun setHasCommittedLiveFrame(committed: Boolean) {
        if (hasCommittedLiveFrame == committed) return
        hasCommittedLiveFrame = committed
        committedFrameListener?.invoke(committed)
    }

    fun configure(
        videoAspectRatio: Float?,
        featherBottomFraction: Float,
        onAttachSurface: (Surface) -> Unit,
        onDetachSurface: (Surface?) -> Unit,
        edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
        onFrameUpdated: (() -> Unit)? = null,
        mediaKey: String? = null,
    ) {
        if (this.mediaKey != mediaKey) {
            this.mediaKey = mediaKey
            setHasCommittedLiveFrame(false)
        }
        val ratioChanged = this.videoAspectRatio != videoAspectRatio || this.edgeMargins != edgeMargins
        val clampedFeather = featherBottomFraction.coerceIn(0f, 0.45f)
        val featherChanged = abs(this.featherBottomFraction - clampedFeather) > 0.001f

        this.videoAspectRatio = videoAspectRatio
        this.edgeMargins = edgeMargins
        this.featherBottomFraction = clampedFeather
        this.attachCallback = onAttachSurface
        this.detachCallback = onDetachSurface
        this.frameUpdatedCallback = onFrameUpdated

        frozenOverlayView.configureTransform(videoAspectRatio = videoAspectRatio, edgeMargins = edgeMargins)
        if (ratioChanged && textureView.width > 0 && textureView.height > 0) {
            applyCenterCropTransform(textureView.width, textureView.height)
        }
        if (featherChanged) {
            cachedShaderHeight = -1
            cachedBlurHeight = -1
            updateBottomProgressiveBlur(width, height)
            invalidate()
        }
        ensureSurfaceAttached()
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

    fun setFrozenOverlayBitmap(bitmap: Bitmap?) {
        frozenOverlayView.setFrozenBitmap(bitmap)
    }

    fun setStageVisibility(liveVisible: Boolean, frozenOverlayAlpha: Float) {
        val targetTextureAlpha = if (liveVisible) 1f else 0f
        if (textureView.alpha != targetTextureAlpha) {
            textureView.alpha = targetTextureAlpha
        }
        frozenOverlayView.setOverlayAlpha(frozenOverlayAlpha)
    }

    /** Re-attaches an already-available [SurfaceTexture] if no valid [Surface] is currently bound. */
    fun ensureSurfaceAttached() {
        val st = textureView.surfaceTexture ?: return
        if (!textureView.isAvailable) return
        val existing = activeSurface
        if (existing != null && existing.isValid) {
            attachCallback?.invoke(existing)
        } else {
            bindSurfaceTexture(st)
        }
    }

    fun releaseBoundSurface() {
        setHasCommittedLiveFrame(false)
        val old = activeSurface
        activeSurface = null
        detachCallback?.invoke(old)
        old?.release()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cachedShaderHeight = -1
        cachedBlurHeight = -1
        if (w > 0 && h > 0) {
            applyCenterCropTransform(w, h)
            updateBottomProgressiveBlur(w, h)
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f || featherBottomFraction <= 0.005f) {
            super.dispatchDraw(canvas)
            return
        }
        ensureFeatherShader(height)
        val saveCount = canvas.saveLayer(0f, 0f, w, h, null)
        super.dispatchDraw(canvas)
        val featherStartY = h * (1f - featherBottomFraction)
        canvas.drawRect(0f, featherStartY, w, h, dstInPaint)
        canvas.restoreToCount(saveCount)
    }

    private fun bindSurfaceTexture(surfaceTexture: SurfaceTexture) {
        val nextSurface = Surface(surfaceTexture)
        val previous = activeSurface
        activeSurface = nextSurface
        attachCallback?.invoke(nextSurface)
        if (previous != null && previous !== nextSurface) {
            previous.release()
        }
    }

    private fun ensureFeatherShader(viewHeight: Int) {
        if (cachedShaderHeight == viewHeight && abs(cachedShaderFraction - featherBottomFraction) < 0.001f) {
            return
        }
        cachedShaderHeight = viewHeight
        cachedShaderFraction = featherBottomFraction
        val h = viewHeight.toFloat()
        val featherStartY = h * (1f - featherBottomFraction)
        dstInPaint.shader = LinearGradient(
            0f,
            featherStartY,
            0f,
            h,
            FEATHER_STOP_COLORS,
            FEATHER_STOP_FRACTIONS,
            Shader.TileMode.CLAMP,
        )
    }

    /**
     * Applies a single-pass AGSL progressive blur over the bottom `(featherBottomFraction * 0.82f)`
     * band (capped at `24%`) of [stageContentFrame] on API 33+ (covering both live video and frozen
     * overlay identically before the single `DST_IN` feather), rebuilt only on size/fraction changes
     * (zero per-frame allocations at 120Hz).
     */
    private fun updateBottomProgressiveBlur(viewWidth: Int, viewHeight: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (viewWidth <= 1 || viewHeight <= 1 || featherBottomFraction <= 0.005f) {
            if (cachedBlurWidth != 0 || cachedBlurHeight != 0) {
                cachedBlurWidth = 0
                cachedBlurHeight = 0
                cachedBlurFraction = 0f
                stageContentFrame.setRenderEffect(null)
            }
            return
        }
        val blurBandFraction = computeProgressiveBlurBandFraction(featherBottomFraction)
        if (cachedBlurWidth == viewWidth &&
            cachedBlurHeight == viewHeight &&
            abs(cachedBlurFraction - blurBandFraction) < 0.001f
        ) {
            return
        }
        cachedBlurWidth = viewWidth
        cachedBlurHeight = viewHeight
        cachedBlurFraction = blurBandFraction
        val effect = runCatching {
            val shader = RuntimeShader(PROGRESSIVE_BOTTOM_BLUR_AGSL)
            shader.setFloatUniform("resolution", viewWidth.toFloat(), viewHeight.toFloat())
            shader.setFloatUniform("blurStartY", viewHeight.toFloat() * (1f - blurBandFraction))
            val maxRadiusPx = (16f * resources.displayMetrics.density).coerceIn(10f, 44f)
            shader.setFloatUniform("maxRadius", maxRadiusPx)
            RenderEffect.createRuntimeShaderEffect(shader, "content")
        }.getOrNull()
        stageContentFrame.setRenderEffect(effect)
    }

    private fun applyCenterCropTransform(viewWidth: Int, viewHeight: Int) {
        val t = AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(
            viewWidth = viewWidth, viewHeight = viewHeight, videoAspectRatio = videoAspectRatio, margins = edgeMargins,
        )
        transformMatrix.reset()
        transformMatrix.setScale(t.scaleX, t.scaleY, viewWidth * 0.5f, viewHeight * 0.5f)
        if (t.translateYPx != 0f) transformMatrix.postTranslate(0f, t.translateYPx)
        textureView.setTransform(transformMatrix)
    }

    companion object {
        const val DEFAULT_FEATHER_BOTTOM_FRACTION: Float = AnimatedArtworkEdgeSampler.FEATHER_BOTTOM_FRACTION
        internal val FEATHER_STOP_FRACTIONS: FloatArray
            get() = AnimatedArtworkEdgeSampler.FEATHER_STOP_FRACTIONS
        internal val FEATHER_STOP_ALPHAS: FloatArray
            get() = AnimatedArtworkEdgeSampler.FEATHER_STOP_ALPHAS
        private val FEATHER_STOP_COLORS: IntArray = IntArray(AnimatedArtworkEdgeSampler.FEATHER_STOP_ALPHAS.size) { idx ->
            val alphaByte = (AnimatedArtworkEdgeSampler.FEATHER_STOP_ALPHAS[idx] * 255f + 0.5f).toInt().coerceIn(0, 255)
            (alphaByte shl 24) or 0x00FFFFFF
        }
        internal const val PROGRESSIVE_BLUR_BAND_RATIO: Float = 0.82f
        internal const val MAX_PROGRESSIVE_BLUR_BAND_FRACTION: Float = 0.24f

        internal fun computeProgressiveBlurBandFraction(featherBottomFraction: Float): Float =
            (featherBottomFraction.coerceIn(0f, 0.45f) * PROGRESSIVE_BLUR_BAND_RATIO)
                .coerceAtMost(MAX_PROGRESSIVE_BLUR_BAND_FRACTION)
        private val PROGRESSIVE_BOTTOM_BLUR_AGSL: String = """
            uniform shader content;
            uniform float2 resolution;
            uniform float blurStartY;
            uniform float maxRadius;

            half4 main(float2 coord) {
                if (coord.y <= blurStartY) {
                    return content.eval(coord);
                }
                float span = max(resolution.y - blurStartY, 1.0);
                float t = clamp((coord.y - blurStartY) / span, 0.0, 1.0);
                float r = t * t * maxRadius;
                if (r < 0.5) {
                    return content.eval(coord);
                }
                float2 limit = resolution - float2(1.0);
                half4 sum = content.eval(coord) * 0.20;
                sum += content.eval(clamp(coord + float2(r, 0.0), float2(0.0), limit)) * 0.12;
                sum += content.eval(clamp(coord + float2(-r, 0.0), float2(0.0), limit)) * 0.12;
                sum += content.eval(clamp(coord + float2(0.0, r), float2(0.0), limit)) * 0.12;
                sum += content.eval(clamp(coord + float2(0.0, -r), float2(0.0), limit)) * 0.12;
                float d = r * 0.7071;
                sum += content.eval(clamp(coord + float2(d, d), float2(0.0), limit)) * 0.08;
                sum += content.eval(clamp(coord + float2(-d, d), float2(0.0), limit)) * 0.08;
                sum += content.eval(clamp(coord + float2(d, -d), float2(0.0), limit)) * 0.08;
                sum += content.eval(clamp(coord + float2(-d, -d), float2(0.0), limit)) * 0.08;
                return sum;
            }
        """.trimIndent()

        /** Computes center-crop `(scaleX, scaleY)` for `TextureView.setTransform` without edge trim. */
        fun computeCenterCropScale(viewWidth: Int, viewHeight: Int, videoAspectRatio: Float?): Pair<Float, Float> =
            AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(viewWidth, viewHeight, videoAspectRatio)
                .let { it.scaleX to it.scaleY }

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

@Composable
internal fun AnimatedArtworkTextureLayer(
    runtime: AnimatedArtworkRuntime, owner: AnimatedArtworkOwner, videoAspectRatio: Float?,
    featherBottomFraction: Float, alphaProvider: () -> Float, modifier: Modifier = Modifier,
    edgeMargins: VideoEdgeMargins = VideoEdgeMargins(), frozenBitmap: ImageBitmap? = null,
    liveVisibleProvider: () -> Boolean = { true }, frozenOverlayAlphaProvider: () -> Float = { 0f },
    stageHandle: FeatheredArtworkStageHandle? = null, mediaKey: String? = null,
) {
    val hostRef = remember { arrayOfNulls<FeatheredAnimatedArtworkView>(1) }
    val androidFrozenBitmap = remember(frozenBitmap) {
        frozenBitmap?.let { bmp ->
            runCatching { bmp.asAndroidBitmap() }.getOrNull()?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
        }
    }
    fun bindView(view: FeatheredAnimatedArtworkView) {
        hostRef[0] = view
        stageHandle?.attach(view)
        view.configure(
            videoAspectRatio = videoAspectRatio, featherBottomFraction = featherBottomFraction,
            onAttachSurface = { surface -> runtime.videoPool.attachSurface(owner, surface) },
            onDetachSurface = { surface -> runtime.videoPool.detachSurface(owner, surface) },
            edgeMargins = edgeMargins, onFrameUpdated = { runtime.videoPool.notifySurfaceTextureUpdated(owner) },
            mediaKey = mediaKey,
        )
        view.setFrozenOverlayBitmap(androidFrozenBitmap)
    }
    DisposableEffect(runtime, owner, stageHandle) {
        onDispose {
            val host = hostRef[0]
            stageHandle?.detach(host)
            host?.setFrozenOverlayBitmap(null)
            host?.releaseBoundSurface()
            hostRef[0] = null
        }
    }
    AndroidView(
        factory = { ctx -> FeatheredAnimatedArtworkView(ctx).also(::bindView) },
        update = ::bindView,
        modifier = modifier.graphicsLayer { alpha = alphaProvider().coerceIn(0f, 1f) }.drawWithContent {
            hostRef[0]?.setStageVisibility(liveVisible = liveVisibleProvider(), frozenOverlayAlpha = frozenOverlayAlphaProvider())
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
