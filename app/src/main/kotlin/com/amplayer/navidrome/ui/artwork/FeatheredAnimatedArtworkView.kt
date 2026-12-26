package com.amplayer.navidrome.ui.artwork

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.MeltGradientStop
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import kotlin.math.abs

/**
 * Hardware-composited `TextureView` container that:
 * 1. Preserves aspect ratio via center-crop [Matrix] so 1:1 square and 3:4 tall animated covers
 *    never stretch vertically inside viewport-tall stages.
 * 2. Masks the bottom [featherBottomFraction] (default `26%`) with a cubic smoothstep `DST_IN`
 *    alpha gradient inside an isolated hardware `saveLayer`, eliminating any hard horizontal
 *    razor edge at the video bottom seam.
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
    private var featherBottomFraction: Float = DEFAULT_FEATHER_BOTTOM_FRACTION
    private var cachedShaderHeight: Int = -1
    private var cachedShaderFraction: Float = -1f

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
    ) {
        val ratioChanged = this.videoAspectRatio != videoAspectRatio
        val clampedFeather = featherBottomFraction.coerceIn(0f, 0.45f)
        val featherChanged = abs(this.featherBottomFraction - clampedFeather) > 0.001f

        this.videoAspectRatio = videoAspectRatio
        this.featherBottomFraction = clampedFeather
        this.attachCallback = onAttachSurface
        this.detachCallback = onDetachSurface

        if (ratioChanged && textureView.width > 0 && textureView.height > 0) {
            applyCenterCropTransform(textureView.width, textureView.height)
        }
        if (featherChanged) {
            cachedShaderHeight = -1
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
        if (w > 0 && h > 0) {
            applyCenterCropTransform(w, h)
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
        // Cubic smoothstep alpha decay reaching 0x00 cleanly at 98% of height so zero razor seam
        // remains even on 100% black/white high-contrast stripes or saturated split-tone patterns.
        dstInPaint.shader = LinearGradient(
            0f,
            featherStartY,
            0f,
            h,
            intArrayOf(
                0xFFFFFFFF.toInt(),
                0xECFFFFFF.toInt(),
                0xB5FFFFFF.toInt(),
                0x60FFFFFF,
                0x1AFFFFFF,
                0x00FFFFFF,
                0x00FFFFFF,
            ),
            floatArrayOf(0.00f, 0.20f, 0.44f, 0.68f, 0.86f, 0.96f, 1.00f),
            Shader.TileMode.CLAMP,
        )
    }

    private fun applyCenterCropTransform(viewWidth: Int, viewHeight: Int) {
        val (scaleX, scaleY) = computeCenterCropScale(
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            videoAspectRatio = videoAspectRatio,
        )
        transformMatrix.reset()
        transformMatrix.setScale(scaleX, scaleY, viewWidth * 0.5f, viewHeight * 0.5f)
        textureView.setTransform(transformMatrix)
    }

    companion object {
        const val DEFAULT_FEATHER_BOTTOM_FRACTION: Float = 0.26f

        /**
         * Computes center-crop `(scaleX, scaleY)` factors for `TextureView.setTransform` given a
         * view box `(viewWidth, viewHeight)` and decoded [videoAspectRatio] (`width / height`).
         */
        fun computeCenterCropScale(
            viewWidth: Int,
            viewHeight: Int,
            videoAspectRatio: Float?,
        ): Pair<Float, Float> {
            if (viewWidth <= 0 || viewHeight <= 0) return 1f to 1f
            val videoRatio = videoAspectRatio?.takeIf { it.isFinite() && it > 0.05f } ?: return 1f to 1f
            val viewRatio = viewWidth.toFloat() / viewHeight.toFloat()
            if (abs(videoRatio - viewRatio) < 0.005f) return 1f to 1f
            return if (videoRatio > viewRatio) {
                (videoRatio / viewRatio) to 1f
            } else {
                1f to (viewRatio / videoRatio)
            }
        }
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
            )
        },
        modifier = modifier.graphicsLayer {
            alpha = alphaProvider().coerceIn(0f, 1f)
        },
    )
}

/**
 * Subtle top protective scrim (`statusBars + 32.dp`) keeping system status-bar glyphs legible over
 * bright or pure-white animated artwork while remaining virtually invisible on dark covers.
 */
@Composable
internal fun AnimatedArtworkTopStatusBarScrim(
    topLuminance: Float,
    alphaProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val scrimHeight = statusTop + 32.dp
    val peakAlpha = remember(topLuminance) {
        AnimatedArtworkEdgeSampler.computeTopStatusBarScrimPeakAlpha(topLuminance)
    }
    val stops = remember(peakAlpha) {
        arrayOf(
            0.00f to Color.Black.copy(alpha = peakAlpha),
            0.55f to Color.Black.copy(alpha = peakAlpha * 0.43f),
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
) {
    val centerPairs = remember(centerStops) { centerStops.map { it.fraction to it.color }.toTypedArray() }
    val leftPairs = remember(leftStops) { leftStops.map { it.fraction to it.color }.toTypedArray() }
    val rightPairs = remember(rightStops) { rightStops.map { it.fraction to it.color }.toTypedArray() }
    val topPairs = remember(topScrimStops) { topScrimStops.map { it.fraction to it.color }.toTypedArray() }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer { alpha = alphaProvider().coerceIn(0f, 1f) },
    ) {
        if (size.width <= 1f || size.height <= 1f) return@Canvas
        if (topPairs.isNotEmpty()) {
            drawRect(brush = Brush.verticalGradient(colorStops = topPairs, startY = 0f, endY = size.height))
        }
        drawRect(brush = Brush.verticalGradient(colorStops = centerPairs, startY = 0f, endY = size.height))
        if (hasHorizontalHueSplit && leftPairs.isNotEmpty() && rightPairs.isNotEmpty()) {
            val leftBottom = leftPairs.last().second
            val rightBottom = rightPairs.last().second
            val glowRadius = maxOf(size.width * 0.85f, size.height * 0.42f)
            val centerY = size.height * 0.74f
            drawRect(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.00f to leftBottom.copy(alpha = 0.32f),
                        0.55f to leftBottom.copy(alpha = 0.12f),
                        1.00f to Color.Transparent,
                    ),
                    center = Offset(0f, centerY),
                    radius = glowRadius,
                ),
            )
            drawRect(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.00f to rightBottom.copy(alpha = 0.32f),
                        0.55f to rightBottom.copy(alpha = 0.12f),
                        1.00f to Color.Transparent,
                    ),
                    center = Offset(size.width, centerY),
                    radius = glowRadius,
                ),
            )
        }
    }
}
