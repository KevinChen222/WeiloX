package com.amplayer.navidrome.ui.artwork

import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/**
 * Bounded synchronous `TextureView` frame-capture helpers used by Album Detail and Now Playing
 * animated artwork layers for warm poster persistence, pause/sub-view hold frames, and live
 * handoff snapshots.
 */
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
