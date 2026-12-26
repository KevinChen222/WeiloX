package com.amplayer.navidrome.ui.artwork

import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkTopBorderDetector
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins

/**
 * Shared frozen/poster frame renderer matching [FeatheredAnimatedArtworkView]'s exact
 * `computeTrimmedCenterCropTransform` overscan and multi-stop `DST_IN` bottom feathering so
 * Frame-0 cached posters, live `TextureView`, and paused/closing frames align with 0px shift.
 */
@Composable
internal fun AnimatedArtworkFeatheredFrozenFrame(
    bitmap: ImageBitmap,
    featherBottomFraction: Float,
    alphaProvider: () -> Float,
    modifier: Modifier = Modifier,
    edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
) {
    val clampedFeather = featherBottomFraction.coerceIn(0f, 0.45f)
    val hasTrim = edgeMargins.hasTrim
    val bmpRatio = if (bitmap.height > 0) bitmap.width.toFloat() / bitmap.height.toFloat() else null
    Box(
        modifier = modifier
            .clipToBounds()
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
                alpha = alphaProvider().coerceIn(0f, 1f)
            }
            .drawWithCache {
                val maskBrush = if (clampedFeather > 0.005f && size.height > 1f) {
                    val startFrac = (1f - clampedFeather).coerceIn(0f, 1f)
                    val stops = Array(FeatheredAnimatedArtworkView.FEATHER_STOP_FRACTIONS.size + 1) { idx ->
                        if (idx == 0) 0f to Color.White
                        else {
                            val sIdx = idx - 1
                            val frac = (startFrac + FeatheredAnimatedArtworkView.FEATHER_STOP_FRACTIONS[sIdx] * clampedFeather).coerceIn(0f, 1f)
                            frac to Color.White.copy(alpha = FeatheredAnimatedArtworkView.FEATHER_STOP_ALPHAS[sIdx])
                        }
                    }
                    Brush.verticalGradient(colorStops = stops, startY = 0f, endY = size.height)
                } else null
                onDrawWithContent {
                    drawContent()
                    if (maskBrush != null) drawRect(brush = maskBrush, blendMode = BlendMode.DstIn)
                }
            },
    ) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = if (hasTrim) ContentScale.FillBounds else ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    if (hasTrim) {
                        val t = AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(
                            size.width.toInt(), size.height.toInt(), bmpRatio, edgeMargins,
                        )
                        transformOrigin = TransformOrigin.Center
                        scaleX = t.scaleX; scaleY = t.scaleY; translationY = t.translateYPx
                    }
                },
        )
    }
}

internal fun computeFrozenFrameCaptureSize(
    viewWidth: Int, viewHeight: Int, videoAspectRatio: Float?, maxDim: Int = 720,
): Pair<Int, Int> {
    val safeW = viewWidth.coerceAtLeast(1); val safeH = viewHeight.coerceAtLeast(1)
    val ratio = videoAspectRatio?.takeIf { it.isFinite() && it > 0.05f } ?: (safeW.toFloat() / safeH.toFloat())
    val cap = maxDim.coerceAtLeast(1)
    return if (ratio >= 1f) {
        val targetW = minOf(safeW, cap); targetW to (targetW / ratio).toInt().coerceAtLeast(1)
    } else {
        val targetH = minOf(safeH, cap); (targetH * ratio).toInt().coerceAtLeast(1) to targetH
    }
}

internal fun captureVisibleTextureFrame(
    rootView: View, targetWindowBounds: Rect?, videoAspectRatio: Float?,
): ImageBitmap? = findMatchingTextureView(rootView, targetWindowBounds)?.let { captureTextureBitmap(it, videoAspectRatio) }

/** Captures the topmost visible [TextureView] overlapping [targetWindowBounds] in reverse Z-order. */
internal fun captureTopmostVisibleTextureFrame(
    rootView: View, targetWindowBounds: Rect?, videoAspectRatio: Float?,
): ImageBitmap? = (findTopmostMatchingTextureView(rootView, targetWindowBounds)
    ?: findMatchingTextureView(rootView, targetWindowBounds))
    ?.let { captureTextureBitmap(it, videoAspectRatio) }

internal fun findMatchingTextureView(view: View, targetWindowBounds: Rect?): TextureView? {
    if (isMatchingTextureView(view, targetWindowBounds)) return view as TextureView
    if (view is ViewGroup) {
        for (i in 0 until view.childCount) findMatchingTextureView(view.getChildAt(i), targetWindowBounds)?.let { return it }
    }
    return null
}

private fun findTopmostMatchingTextureView(view: View, targetWindowBounds: Rect?): TextureView? {
    if (view is ViewGroup) {
        for (i in view.childCount - 1 downTo 0) findTopmostMatchingTextureView(view.getChildAt(i), targetWindowBounds)?.let { return it }
    }
    return if (isMatchingTextureView(view, targetWindowBounds)) view as TextureView else null
}

private fun isMatchingTextureView(view: View, targetWindowBounds: Rect?): Boolean {
    if (view !is TextureView || !view.isAvailable || !view.isShown || view.width <= 0 || view.height <= 0) return false
    if (targetWindowBounds == null || targetWindowBounds.isEmpty) return true
    val loc = IntArray(2); view.getLocationInWindow(loc)
    val rect = Rect(loc[0].toFloat(), loc[1].toFloat(), (loc[0] + view.width).toFloat(), (loc[1] + view.height).toFloat())
    return rect.overlaps(targetWindowBounds)
}

private fun captureTextureBitmap(texture: TextureView, videoAspectRatio: Float?): ImageBitmap? {
    if (!texture.isAvailable || texture.width <= 0 || texture.height <= 0) return null
    val (targetW, targetH) = computeFrozenFrameCaptureSize(texture.width, texture.height, videoAspectRatio)
    return try { texture.getBitmap(targetW, targetH)?.asImageBitmap() } catch (_: Throwable) { null }
}
