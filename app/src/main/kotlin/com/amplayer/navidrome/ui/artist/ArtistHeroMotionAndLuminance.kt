package com.amplayer.navidrome.ui.artist

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import kotlin.math.ceil
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val ARTIST_HERO_CLICKABLE_ALPHA_THRESHOLD = 0.05f
private const val LUMINANCE_SAMPLE_DIM = 32

internal fun computeArtistHeroScrollDistancePx(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffsetPx: Int,
    heroHeightPx: Float,
): Float {
    val safeHeroHeight = heroHeightPx.coerceAtLeast(0f)
    val indexOffset = firstVisibleItemIndex.coerceAtLeast(0) * safeHeroHeight
    return indexOffset + firstVisibleItemScrollOffsetPx.coerceAtLeast(0).toFloat()
}

internal fun computeArtistHeroImageParallaxCompensationPx(
    scrollDistancePx: Float,
    heroHeightPx: Float,
): Float = 0.25f * scrollDistancePx.coerceIn(0f, heroHeightPx.coerceAtLeast(0f))

internal fun computeArtistHeroForegroundAlpha(
    scrollDistancePx: Float,
    heroHeightPx: Float,
): Float {
    if (heroHeightPx <= 0f) return 1f
    return ((0.66f * heroHeightPx - scrollDistancePx) / (0.23f * heroHeightPx)).coerceIn(0f, 1f)
}

internal class ArtistHeroLuminanceGrid(
    val width: Int,
    val height: Int,
    val values: FloatArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ArtistHeroLuminanceGrid) return false
        return width == other.width && height == other.height && values.contentEquals(other.values)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + values.contentHashCode()
        return result
    }
}

internal fun sampleHeroLuminanceGrid(
    argbPixels: IntArray,
    bitmapWidth: Int,
    bitmapHeight: Int,
    gridSize: Int = 16,
): ArtistHeroLuminanceGrid {
    if (bitmapWidth <= 0 || bitmapHeight <= 0 || gridSize <= 0 || argbPixels.size < bitmapWidth * bitmapHeight) {
        return ArtistHeroLuminanceGrid(0, 0, FloatArray(0))
    }
    val side = min(bitmapWidth, bitmapHeight)
    if (side <= 0) return ArtistHeroLuminanceGrid(0, 0, FloatArray(0))
    val cropLeft = (bitmapWidth - side) / 2
    val cropTop = (bitmapHeight - side) / 2
    val values = FloatArray(gridSize * gridSize)
    for (gy in 0 until gridSize) {
        val y0 = cropTop + (gy * side) / gridSize
        val y1 = (cropTop + ((gy + 1) * side) / gridSize).coerceAtLeast(y0 + 1).coerceAtMost(cropTop + side)
        for (gx in 0 until gridSize) {
            val x0 = cropLeft + (gx * side) / gridSize
            val x1 = (cropLeft + ((gx + 1) * side) / gridSize).coerceAtLeast(x0 + 1).coerceAtMost(cropLeft + side)
            var sum = 0f
            var count = 0
            for (y in y0 until y1) {
                val rowOffset = y * bitmapWidth
                for (x in x0 until x1) {
                    val color = argbPixels[rowOffset + x]
                    val red = ((color shr 16) and 0xFF) / 255f
                    val green = ((color shr 8) and 0xFF) / 255f
                    val blue = (color and 0xFF) / 255f
                    sum += 0.2126f * red + 0.7152f * green + 0.0722f * blue
                    count++
                }
            }
            values[gy * gridSize + gx] = if (count > 0) sum / count else 0f
        }
    }
    return ArtistHeroLuminanceGrid(gridSize, gridSize, values)
}

internal fun sampleRegionLuminance(
    grid: ArtistHeroLuminanceGrid,
    leftFraction: Float,
    rightFraction: Float,
    topFraction: Float,
    bottomFraction: Float,
): Float {
    if (grid.width <= 0 || grid.height <= 0 || grid.values.isEmpty()) return 0f
    val left = leftFraction.coerceIn(0f, 1f)
    val right = rightFraction.coerceIn(0f, 1f)
    val top = topFraction.coerceIn(0f, 1f)
    val bottom = bottomFraction.coerceIn(0f, 1f)
    if (right <= left || bottom < top) return 0f
    val x0 = (left * grid.width).toInt().coerceIn(0, grid.width - 1)
    val x1 = ceil(right * grid.width).toInt().coerceIn(x0 + 1, grid.width)
    // Guard bottom <= top at the hero bottom edge (topFraction >= 1f) by sampling the last row
    // instead of returning 0f and flashing dark controls right before leaving the hero.
    val y0 = (top * grid.height).toInt().coerceIn(0, grid.height - 1)
    val y1 = if (bottom <= top) {
        (y0 + 1).coerceAtMost(grid.height)
    } else {
        ceil(bottom * grid.height).toInt().coerceIn(y0 + 1, grid.height)
    }
    var sum = 0f
    var count = 0
    for (y in y0 until y1) {
        val rowOffset = y * grid.width
        for (x in x0 until x1) {
            sum += grid.values[rowOffset + x]
            count++
        }
    }
    return if (count > 0) sum / count else 0f
}

internal fun resolveCornerIsLightSurface(
    isOverHero: Boolean,
    isDarkTheme: Boolean,
    grid: ArtistHeroLuminanceGrid?,
    scrollDistancePx: Float,
    heroHeightPx: Float,
    topBarTopPx: Float,
    topBarBottomPx: Float,
    leftFraction: Float,
    rightFraction: Float,
    previousIsLight: Boolean,
    parallaxSpeedRatio: Float = 0.75f,
): Boolean {
    if (!isOverHero) return !isDarkTheme
    if (grid == null || heroHeightPx <= 0f) return false
    val topFraction = ((parallaxSpeedRatio * scrollDistancePx + topBarTopPx) / heroHeightPx).coerceIn(0f, 1f)
    val bottomFraction = ((parallaxSpeedRatio * scrollDistancePx + topBarBottomPx) / heroHeightPx).coerceIn(0f, 1f)
    val luminance = sampleRegionLuminance(grid, leftFraction, rightFraction, topFraction, bottomFraction)
    return when {
        luminance >= 0.62f -> true
        luminance <= 0.50f -> false
        else -> previousIsLight
    }
}

/**
 * Copies hardware-backed bitmaps to a temporary software buffer for the duration of [block] and
 * always recycles only the temporary copy in `finally`, leaving the caller's bitmap untouched.
 */
internal inline fun <T, R> withHardwareBitmapCopy(
    bitmap: T,
    isHardware: (T) -> Boolean,
    copyToSoftware: (T) -> T?,
    recycle: (T) -> Unit,
    block: (T) -> R,
): R? {
    var softwareTemp: T? = null
    return try {
        val readable = if (isHardware(bitmap)) {
            val copy = copyToSoftware(bitmap) ?: return null
            if (copy !== bitmap) softwareTemp = copy
            copy
        } else {
            bitmap
        }
        block(readable)
    } finally {
        val temp = softwareTemp
        if (temp != null && temp !== bitmap) {
            recycle(temp)
        }
    }
}

/**
 * Downscales the hero bitmap to a tiny `32x32` center-cropped software buffer before reading
 * pixels. Hardware-backed bitmaps (`Bitmap.Config.HARDWARE`) are copied to a temporary
 * `ARGB_8888` software bitmap first and recycled in `finally` without recycling the caller's bitmap.
 */
internal suspend fun extractHeroLuminanceGrid(bitmap: Bitmap): ArtistHeroLuminanceGrid? =
    withContext(Dispatchers.Default) {
        runSuspendCatching {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return@runSuspendCatching null
            withHardwareBitmapCopy(
                bitmap = bitmap,
                isHardware = { it.config == Bitmap.Config.HARDWARE },
                copyToSoftware = { it.copy(Bitmap.Config.ARGB_8888, false) },
                recycle = { if (!it.isRecycled) it.recycle() },
            ) { readable ->
                val side = min(readable.width, readable.height)
                if (side <= 0) return@withHardwareBitmapCopy null
                val cropLeft = (readable.width - side) / 2
                val cropTop = (readable.height - side) / 2
                val tiny = Bitmap.createBitmap(LUMINANCE_SAMPLE_DIM, LUMINANCE_SAMPLE_DIM, Bitmap.Config.ARGB_8888)
                try {
                    val srcRect = Rect(cropLeft, cropTop, cropLeft + side, cropTop + side)
                    val dstRect = Rect(0, 0, LUMINANCE_SAMPLE_DIM, LUMINANCE_SAMPLE_DIM)
                    Canvas(tiny).drawBitmap(readable, srcRect, dstRect, Paint(Paint.FILTER_BITMAP_FLAG))
                    val pixels = IntArray(LUMINANCE_SAMPLE_DIM * LUMINANCE_SAMPLE_DIM)
                    tiny.getPixels(pixels, 0, LUMINANCE_SAMPLE_DIM, 0, 0, LUMINANCE_SAMPLE_DIM, LUMINANCE_SAMPLE_DIM)
                    sampleHeroLuminanceGrid(pixels, LUMINANCE_SAMPLE_DIM, LUMINANCE_SAMPLE_DIM)
                } finally {
                    if (!tiny.isRecycled) tiny.recycle()
                }
            }
        }.getOrNull()
    }
