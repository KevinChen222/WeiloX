package com.amplayer.navidrome.ui.artist

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val ARTIST_HERO_CLICKABLE_ALPHA_THRESHOLD = 0.05f
private const val LUMINANCE_SAMPLE_DIM = 32
private const val CONTINUOUS_LUMINANCE_EDGE0 = 0.42f
private const val CONTINUOUS_LUMINANCE_EDGE1 = 0.68f
private const val IOS26_BOTTOM_SCRIM_START_Y = 0.66f
private const val IOS26_BOTTOM_SCRIM_MAX_ALPHA = 0.56f

internal fun artistSmoothstep(edge0: Float, edge1: Float, value: Float): Float {
    if (!value.isFinite() || !edge0.isFinite() || !edge1.isFinite() || edge1 <= edge0) return 0f
    val t = ((value - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

internal fun mapLuminanceToLightWeight(luminance: Float): Float =
    artistSmoothstep(CONTINUOUS_LUMINANCE_EDGE0, CONTINUOUS_LUMINANCE_EDGE1, luminance)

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

internal fun sampleGridBilinear(
    grid: ArtistHeroLuminanceGrid,
    u: Float,
    v: Float,
): Float {
    if (grid.width <= 0 || grid.height <= 0 || grid.values.isEmpty()) return 0f
    val safeU = if (u.isFinite()) u.coerceIn(0f, 1f) else 0f
    val safeV = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f
    val fx = (safeU * grid.width - 0.5f).coerceIn(0f, (grid.width - 1).toFloat())
    val fy = (safeV * grid.height - 0.5f).coerceIn(0f, (grid.height - 1).toFloat())
    val x0 = fx.toInt()
    val y0 = fy.toInt()
    val x1 = (x0 + 1).coerceAtMost(grid.width - 1)
    val y1 = (y0 + 1).coerceAtMost(grid.height - 1)
    val tx = fx - x0
    val ty = fy - y0
    val row0 = y0 * grid.width
    val row1 = y1 * grid.width
    val top = grid.values[row0 + x0] + (grid.values[row0 + x1] - grid.values[row0 + x0]) * tx
    val bottom = grid.values[row1 + x0] + (grid.values[row1 + x1] - grid.values[row1 + x0]) * tx
    return top + (bottom - top) * ty
}

internal fun sampleRegionLuminanceBilinear(
    grid: ArtistHeroLuminanceGrid,
    leftFraction: Float,
    rightFraction: Float,
    topFraction: Float,
    bottomFraction: Float,
): Float {
    if (grid.width <= 0 || grid.height <= 0 || grid.values.isEmpty()) return 0f
    val left = if (leftFraction.isFinite()) leftFraction.coerceIn(0f, 1f) else 0f
    val right = if (rightFraction.isFinite()) rightFraction.coerceIn(0f, 1f) else 0f
    val top = if (topFraction.isFinite()) topFraction.coerceIn(0f, 1f) else 0f
    val bottom = if (bottomFraction.isFinite()) bottomFraction.coerceIn(0f, 1f) else 0f
    if (right <= left || bottom < top) return 0f
    var sum = 0f
    for (iy in 0 until 3) {
        val ty = (iy + 0.5f) / 3f
        val v = if (bottom <= top) top else top + (bottom - top) * ty
        for (ix in 0 until 3) {
            val tx = (ix + 0.5f) / 3f
            val u = left + (right - left) * tx
            sum += sampleGridBilinear(grid, u, v)
        }
    }
    return sum / 9f
}

internal fun computeArtistIos26BottomScrimAlpha(heroYFraction: Float): Float {
    if (!heroYFraction.isFinite() || heroYFraction <= IOS26_BOTTOM_SCRIM_START_Y) return 0f
    val progress = ((heroYFraction - IOS26_BOTTOM_SCRIM_START_Y) / (1f - IOS26_BOTTOM_SCRIM_START_Y)).coerceIn(0f, 1f)
    return progress * IOS26_BOTTOM_SCRIM_MAX_ALPHA
}

internal fun computeArtistIos26HeroExitProgress(
    scrollDistancePx: Float,
    heroHeightPx: Float,
    scrimHeightPx: Float,
    topBarTopPx: Float,
): Float {
    if (!scrollDistancePx.isFinite() || !heroHeightPx.isFinite() || heroHeightPx <= 0f) return 1f
    val safeScrim = if (scrimHeightPx.isFinite()) scrimHeightPx.coerceAtLeast(0f) else 0f
    val safeTop = if (topBarTopPx.isFinite()) topBarTopPx.coerceAtLeast(0f) else 0f
    val edge0 = (heroHeightPx - safeScrim).coerceAtLeast(0f)
    val edge1 = (heroHeightPx - safeTop).coerceAtLeast(edge0 + 1f)
    return artistSmoothstep(edge0, edge1, scrollDistancePx.coerceAtLeast(0f))
}

internal fun computeArtistIos26HeroLightWeight(
    grid: ArtistHeroLuminanceGrid?,
    hasHeroImage: Boolean,
    heroGridReadyFraction: Float,
    isDarkTheme: Boolean,
    scrollDistancePx: Float,
    heroHeightPx: Float,
    topBarTopPx: Float,
    topBarBottomPx: Float,
    leftFraction: Float,
    rightFraction: Float,
    parallaxSpeedRatio: Float = 0.75f,
): Float {
    val canvasWeight = if (isDarkTheme) 0f else 1f
    val defaultHeroWeight = if (hasHeroImage) 0f else canvasWeight
    if (grid == null || !heroHeightPx.isFinite() || heroHeightPx <= 0f) return defaultHeroWeight
    val safeScroll = if (scrollDistancePx.isFinite()) scrollDistancePx.coerceAtLeast(0f) else 0f
    val imgTop = ((parallaxSpeedRatio * safeScroll + topBarTopPx) / heroHeightPx).coerceIn(0f, 1f)
    val imgBottom = ((parallaxSpeedRatio * safeScroll + topBarBottomPx) / heroHeightPx).coerceIn(0f, 1f)
    val rawLuminance = sampleRegionLuminanceBilinear(grid, leftFraction, rightFraction, imgTop, imgBottom)
    val boxCenterY = ((safeScroll + (topBarTopPx + topBarBottomPx) * 0.5f) / heroHeightPx).coerceIn(0f, 1f)
    val bottomBlackAlpha = computeArtistIos26BottomScrimAlpha(boxCenterY)
    val effectiveLuminance = rawLuminance * (1f - bottomBlackAlpha)
    val sampledWeight = mapLuminanceToLightWeight(effectiveLuminance)
    val safeReady = if (heroGridReadyFraction.isFinite()) heroGridReadyFraction.coerceIn(0f, 1f) else 1f
    return lerp(defaultHeroWeight, sampledWeight, safeReady).coerceIn(0f, 1f)
}

internal fun computeArtistCornerLightWeight(
    grid: ArtistHeroLuminanceGrid?,
    hasHeroImage: Boolean,
    heroGridReadyFraction: Float,
    isDarkTheme: Boolean,
    scrollDistancePx: Float,
    heroHeightPx: Float,
    scrimHeightPx: Float,
    topBarTopPx: Float,
    topBarBottomPx: Float,
    leftFraction: Float,
    rightFraction: Float,
    parallaxSpeedRatio: Float = 0.75f,
): Float {
    val canvasWeight = if (isDarkTheme) 0f else 1f
    val exitProgress = computeArtistIos26HeroExitProgress(
        scrollDistancePx = scrollDistancePx,
        heroHeightPx = heroHeightPx,
        scrimHeightPx = scrimHeightPx,
        topBarTopPx = topBarTopPx,
    )
    if (exitProgress >= 0.999f) return canvasWeight
    val heroWeight = computeArtistIos26HeroLightWeight(
        grid = grid,
        hasHeroImage = hasHeroImage,
        heroGridReadyFraction = heroGridReadyFraction,
        isDarkTheme = isDarkTheme,
        scrollDistancePx = scrollDistancePx,
        heroHeightPx = heroHeightPx,
        topBarTopPx = topBarTopPx,
        topBarBottomPx = topBarBottomPx,
        leftFraction = leftFraction,
        rightFraction = rightFraction,
        parallaxSpeedRatio = parallaxSpeedRatio,
    )
    return lerp(heroWeight, canvasWeight, exitProgress).coerceIn(0f, 1f)
}

internal fun resolveArtistStatusBarIsLight(
    heroLightWeight: Float,
    exitProgress: Float,
    isDarkSurface: Boolean,
): Boolean {
    val canvasWeight = if (isDarkSurface) 0f else 1f
    val clampedExit = if (exitProgress.isFinite()) exitProgress.coerceIn(0f, 1f) else 1f
    val clampedHero = if (heroLightWeight.isFinite()) heroLightWeight.coerceIn(0f, 1f) else canvasWeight
    return lerp(clampedHero, canvasWeight, clampedExit) >= 0.5f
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

internal fun resolveCropSourceRect(
    bitmapWidth: Int,
    bitmapHeight: Int,
    targetAspectRatio: Float = 1f,
    alignment: Alignment = Alignment.Center,
): Rect {
    val safeAspect = targetAspectRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
    val bmpAspect = bitmapWidth.toFloat() / bitmapHeight.coerceAtLeast(1).toFloat()
    val cropWidth: Int
    val cropHeight: Int
    if (bmpAspect > safeAspect) {
        cropHeight = bitmapHeight
        cropWidth = (bitmapHeight * safeAspect).roundToInt().coerceIn(1, bitmapWidth)
    } else {
        cropWidth = bitmapWidth
        cropHeight = (bitmapWidth / safeAspect).roundToInt().coerceIn(1, bitmapHeight)
    }
    val bias = alignment as? BiasAlignment
    val hFrac = ((bias?.horizontalBias ?: 0f) + 1f) * 0.5f
    val vFrac = ((bias?.verticalBias ?: 0f) + 1f) * 0.5f
    val cropLeft = ((bitmapWidth - cropWidth) * hFrac).roundToInt().coerceIn(0, (bitmapWidth - cropWidth).coerceAtLeast(0))
    val cropTop = ((bitmapHeight - cropHeight) * vFrac).roundToInt().coerceIn(0, (bitmapHeight - cropHeight).coerceAtLeast(0))
    return Rect(cropLeft, cropTop, cropLeft + cropWidth, cropTop + cropHeight)
}

/**
 * Downscales the hero bitmap to a tiny `32x32` software buffer cropped to match the hero's
 * [targetAspectRatio] and [alignment] before reading pixels. Hardware-backed bitmaps
 * (`Bitmap.Config.HARDWARE`) are copied to a temporary `ARGB_8888` software bitmap first and
 * recycled in `finally` without recycling the caller's bitmap.
 */
internal suspend fun extractHeroLuminanceGrid(
    bitmap: Bitmap,
    targetAspectRatio: Float = 1f,
    alignment: Alignment = Alignment.Center,
): ArtistHeroLuminanceGrid? =
    withContext(Dispatchers.Default) {
        runSuspendCatching {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return@runSuspendCatching null
            withHardwareBitmapCopy(
                bitmap = bitmap,
                isHardware = { it.config == Bitmap.Config.HARDWARE },
                copyToSoftware = { it.copy(Bitmap.Config.ARGB_8888, false) },
                recycle = { if (!it.isRecycled) it.recycle() },
            ) { readable ->
                val srcRect = resolveCropSourceRect(
                    bitmapWidth = readable.width,
                    bitmapHeight = readable.height,
                    targetAspectRatio = targetAspectRatio,
                    alignment = alignment,
                )
                if (srcRect.width() <= 0 || srcRect.height() <= 0) return@withHardwareBitmapCopy null
                val tiny = Bitmap.createBitmap(LUMINANCE_SAMPLE_DIM, LUMINANCE_SAMPLE_DIM, Bitmap.Config.ARGB_8888)
                try {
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
