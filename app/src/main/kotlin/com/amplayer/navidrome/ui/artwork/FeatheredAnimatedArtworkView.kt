package com.amplayer.navidrome.ui.artwork

import android.content.Context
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkTopBorderDetector
import com.amplayer.navidrome.core.designsystem.theme.MeltGradientStop
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import kotlin.math.abs

/**
 * Hardware-composited `TextureView` container that:
 * 1. Preserves aspect ratio via center-crop [Matrix] so 1:1 square and 3:4 tall animated covers
 *    never stretch vertically inside viewport-tall stages.
 * 2. Masks the bottom [featherBottomFraction] (default `34%`) with a gentle multi-stop `DST_IN`
 *    alpha gradient inside an isolated hardware `saveLayer`, paired with a cached API 33+ AGSL
 *    progressive bottom blur (0 per-frame allocations) to dissolve the lower seam smoothly.
 * 3. Re-verifies surface validity on Compose updates so theme switches or overlay resumes never
 *    strand an already-available [SurfaceTexture] without a bound ExoPlayer [Surface].
 */
internal class FeatheredAnimatedArtworkView(
    context: Context,
) : FrameLayout(context) {

    private val textureView = TextureView(context).apply {
        isOpaque = false
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER)
    }

    private val dstInPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private val transformMatrix = Matrix()

    private var activeSurface: Surface? = null
    private var attachCallback: ((Surface) -> Unit)? = null
    private var detachCallback: ((Surface?) -> Unit)? = null
    private var videoAspectRatio: Float? = null
    private var edgeMargins: VideoEdgeMargins = VideoEdgeMargins()
    private var featherBottomFraction: Float = DEFAULT_FEATHER_BOTTOM_FRACTION
    private var cachedShaderHeight: Int = -1
    private var cachedShaderFraction: Float = -1f
    private var cachedBlurWidth: Int = -1
    private var cachedBlurHeight: Int = -1
    private var cachedBlurFraction: Float = -1f

    init {
        setWillNotDraw(false)
        clipChildren = true
        clipToPadding = true
        addView(textureView)
        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                bindSurfaceTexture(st)
                applyCenterCropTransform(width, height)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                applyCenterCropTransform(width, height)
                ensureSurfaceAttached()
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                releaseBoundSurface()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
    }

    fun configure(
        videoAspectRatio: Float?,
        featherBottomFraction: Float,
        onAttachSurface: (Surface) -> Unit,
        onDetachSurface: (Surface?) -> Unit,
        edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
    ) {
        val ratioChanged = this.videoAspectRatio != videoAspectRatio || this.edgeMargins != edgeMargins
        val clampedFeather = featherBottomFraction.coerceIn(0f, 0.45f)
        val featherChanged = abs(this.featherBottomFraction - clampedFeather) > 0.001f

        this.videoAspectRatio = videoAspectRatio
        this.edgeMargins = edgeMargins
        this.featherBottomFraction = clampedFeather
        this.attachCallback = onAttachSurface
        this.detachCallback = onDetachSurface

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
     * Applies a single-pass AGSL progressive blur over the bottom ~26% of [textureView] on API 33+,
     * rebuilt only on size/fraction changes (zero per-frame allocations at 120Hz). Older APIs
     * rely on the wider 34% multi-stop feather gradient seamlessly dissolving into the melt layer.
     */
    private fun updateBottomProgressiveBlur(viewWidth: Int, viewHeight: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (viewWidth <= 1 || viewHeight <= 1 || featherBottomFraction <= 0.005f) {
            if (cachedBlurWidth != 0 || cachedBlurHeight != 0) {
                cachedBlurWidth = 0
                cachedBlurHeight = 0
                cachedBlurFraction = 0f
                textureView.setRenderEffect(null)
            }
            return
        }
        val blurBandFraction = featherBottomFraction.coerceAtMost(MAX_PROGRESSIVE_BLUR_BAND_FRACTION)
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
        textureView.setRenderEffect(effect)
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
        // Wide gentle S-curve alpha decay across bottom ~34% reaching 0x00 cleanly before bottom edge.
        internal val FEATHER_STOP_FRACTIONS: FloatArray =
            floatArrayOf(0.00f, 0.16f, 0.34f, 0.52f, 0.70f, 0.85f, 0.95f, 1.00f)
        internal val FEATHER_STOP_ALPHAS: FloatArray =
            floatArrayOf(1.000f, 0.949f, 0.820f, 0.600f, 0.322f, 0.102f, 0.000f, 0.000f)
        private val FEATHER_STOP_COLORS: IntArray = intArrayOf(
            0xFFFFFFFF.toInt(), 0xF2FFFFFF.toInt(), 0xD1FFFFFF.toInt(), 0x99FFFFFF.toInt(),
            0x52FFFFFF, 0x1AFFFFFF, 0x00FFFFFF, 0x00FFFFFF,
        )
        private const val MAX_PROGRESSIVE_BLUR_BAND_FRACTION: Float = 0.28f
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
    }
}

@Composable
internal fun AnimatedArtworkTextureLayer(
    runtime: AnimatedArtworkRuntime,
    owner: AnimatedArtworkOwner,
    videoAspectRatio: Float?,
    featherBottomFraction: Float,
    alphaProvider: () -> Float,
    modifier: Modifier = Modifier,
    edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
) {
    val hostRef = remember { arrayOfNulls<FeatheredAnimatedArtworkView>(1) }
    DisposableEffect(runtime, owner) {
        onDispose {
            hostRef[0]?.releaseBoundSurface()
            hostRef[0] = null
        }
    }
    AndroidView(
        factory = { ctx ->
            FeatheredAnimatedArtworkView(ctx).also { view ->
                hostRef[0] = view
                view.configure(
                    videoAspectRatio = videoAspectRatio,
                    featherBottomFraction = featherBottomFraction,
                    onAttachSurface = { surface -> runtime.videoPool.attachSurface(owner, surface) },
                    onDetachSurface = { surface -> runtime.videoPool.detachSurface(owner, surface) },
                    edgeMargins = edgeMargins,
                )
            }
        },
        update = { view ->
            hostRef[0] = view
            view.configure(
                videoAspectRatio = videoAspectRatio,
                featherBottomFraction = featherBottomFraction,
                onAttachSurface = { surface -> runtime.videoPool.attachSurface(owner, surface) },
                onDetachSurface = { surface -> runtime.videoPool.detachSurface(owner, surface) },
                edgeMargins = edgeMargins,
            )
        },
        modifier = modifier.graphicsLayer {
            alpha = alphaProvider().coerceIn(0f, 1f)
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
    topLuminance: Float,
    alphaProvider: () -> Float,
    modifier: Modifier = Modifier,
    tintColor: Color = Color(0xFF1F1F1F),
) {
    val peakAlpha = remember(topLuminance) {
        AnimatedArtworkEdgeSampler.computeTopStatusBarScrimPeakAlpha(topLuminance)
    }
    if (peakAlpha <= 0.001f) return
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val scrimHeight = statusTop + 52.dp
    val stops = remember(peakAlpha, tintColor) {
        arrayOf(
            0.00f to tintColor.copy(alpha = peakAlpha),
            0.35f to tintColor.copy(alpha = peakAlpha * 0.58f),
            0.72f to tintColor.copy(alpha = peakAlpha * 0.18f),
            1.00f to Color.Transparent,
        )
    }
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(scrimHeight)
            .graphicsLayer { alpha = alphaProvider().coerceIn(0f, 1f) },
    ) {
        if (size.width <= 1f || size.height <= 1f) return@Canvas
        drawRect(brush = Brush.verticalGradient(colorStops = stops, startY = 0f, endY = size.height))
    }
}

@Composable
internal fun AnimatedArtworkMeltGradientCanvas(
    centerStops: List<MeltGradientStop>,
    leftStops: List<MeltGradientStop>,
    rightStops: List<MeltGradientStop>,
    hasHorizontalHueSplit: Boolean,
    topScrimStops: List<MeltGradientStop> = emptyList(),
    alphaProvider: () -> Float,
    modifier: Modifier = Modifier,
    scrollOffsetPxProvider: (() -> Float)? = null,
    splitGlowAlphaMultiplierProvider: (() -> Float)? = null,
) {
    val centerPairs = remember(centerStops) { centerStops.map { it.fraction to it.color }.toTypedArray() }
    val leftBottom = remember(leftStops) { leftStops.lastOrNull()?.color }
    val rightBottom = remember(rightStops) { rightStops.lastOrNull()?.color }
    val topPairs = remember(topScrimStops) { topScrimStops.map { it.fraction to it.color }.toTypedArray() }
    val solidEndColor = remember(centerStops) { centerStops.lastOrNull()?.color }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer { alpha = alphaProvider().coerceIn(0f, 1f) }
            .drawWithCache {
                val centerBrush = if (size.width > 1f && size.height > 1f && centerPairs.isNotEmpty()) {
                    Brush.verticalGradient(colorStops = centerPairs, startY = 0f, endY = size.height)
                } else {
                    null
                }
                val topBrush = if (size.width > 1f && size.height > 1f && topPairs.isNotEmpty()) {
                    Brush.verticalGradient(colorStops = topPairs, startY = 0f, endY = size.height)
                } else {
                    null
                }
                val glowRadius = maxOf(size.width * 0.85f, size.height * 0.42f)
                val baseGlowCenterY = size.height * 0.74f
                val leftGlowBrush = if (hasHorizontalHueSplit && leftBottom != null && size.width > 1f && size.height > 1f) {
                    Brush.radialGradient(
                        colorStops = arrayOf(
                            0.00f to leftBottom.copy(alpha = 0.32f),
                            0.55f to leftBottom.copy(alpha = 0.12f),
                            1.00f to Color.Transparent,
                        ),
                        center = Offset(0f, baseGlowCenterY),
                        radius = glowRadius,
                    )
                } else {
                    null
                }
                val rightGlowBrush = if (hasHorizontalHueSplit && rightBottom != null && size.width > 1f && size.height > 1f) {
                    Brush.radialGradient(
                        colorStops = arrayOf(
                            0.00f to rightBottom.copy(alpha = 0.32f),
                            0.55f to rightBottom.copy(alpha = 0.12f),
                            1.00f to Color.Transparent,
                        ),
                        center = Offset(size.width, baseGlowCenterY),
                        radius = glowRadius,
                    )
                } else {
                    null
                }
                onDrawBehind {
                    if (size.width <= 1f || size.height <= 1f) return@onDrawBehind
                    if (topBrush != null) {
                        drawRect(brush = topBrush)
                    }
                    val scrollShift = (scrollOffsetPxProvider?.invoke() ?: 0f)
                        .let { if (it.isFinite()) it.coerceAtLeast(0f) else 0f }
                    if (centerBrush != null) {
                        when {
                            scrollShift <= 0.5f -> drawRect(brush = centerBrush)
                            scrollShift >= size.height && solidEndColor != null -> drawRect(color = solidEndColor)
                            else -> withTransform({ translate(top = -scrollShift) }) {
                                drawRect(brush = centerBrush, topLeft = Offset(0f, scrollShift), size = size)
                            }
                        }
                    }
                    val glowMult = (splitGlowAlphaMultiplierProvider?.invoke() ?: 1f)
                        .let { if (it.isFinite()) it.coerceIn(0f, 1f) else 1f }
                    if (leftGlowBrush != null && rightGlowBrush != null && glowMult > 0.002f &&
                        baseGlowCenterY - scrollShift + glowRadius > 0f
                    ) {
                        if (scrollShift <= 0.5f) {
                            drawRect(brush = leftGlowBrush, alpha = glowMult)
                            drawRect(brush = rightGlowBrush, alpha = glowMult)
                        } else {
                            withTransform({ translate(top = -scrollShift) }) {
                                drawRect(brush = leftGlowBrush, topLeft = Offset(0f, scrollShift), size = size, alpha = glowMult)
                                drawRect(brush = rightGlowBrush, topLeft = Offset(0f, scrollShift), size = size, alpha = glowMult)
                            }
                        }
                    }
                }
            },
    )
}
