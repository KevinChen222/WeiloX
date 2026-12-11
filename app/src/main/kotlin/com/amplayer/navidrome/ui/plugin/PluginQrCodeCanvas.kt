package com.amplayer.navidrome.ui.plugin

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import kotlin.math.floor
import ui.feice.mochi.shape.MochiRoundedRectangle

internal const val DEFAULT_QR_QUIET_ZONE_MODULES: Int = 4

/**
 * Renders [qrUrl] into a crisp white-backed [Bitmap] with ISO/IEC 18004 >= 4-module quiet zone
 * suitable for gallery export and single-phone scanner apps.
 */
internal fun renderQrCodeToBitmap(
    qrUrl: String,
    quietZoneModules: Int = DEFAULT_QR_QUIET_ZONE_MODULES,
    targetSizePx: Int = 960,
): Bitmap? {
    val matrix = runCatching { QrCodeMatrixEncoder.encode(qrUrl) }.getOrNull() ?: return null
    val safeQuiet = quietZoneModules.coerceAtLeast(DEFAULT_QR_QUIET_ZONE_MODULES)
    val totalModules = matrix.size + safeQuiet * 2
    val modulePx = (targetSizePx / totalModules).coerceAtLeast(4)
    val imageSize = modulePx * totalModules
    val bitmap = Bitmap.createBitmap(imageSize, imageSize, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)
    canvas.drawColor(android.graphics.Color.WHITE)
    val paint = Paint().apply {
        color = 0xFF111113.toInt()
        isAntiAlias = false
        style = Paint.Style.FILL
    }
    val offset = safeQuiet * modulePx
    for (y in 0 until matrix.size) {
        val top = (offset + y * modulePx).toFloat()
        val bottom = top + modulePx
        for (x in 0 until matrix.size) {
            if (matrix.isDark(x, y)) {
                val left = (offset + x * modulePx).toFloat()
                canvas.drawRect(left, top, left + modulePx, bottom, paint)
            }
        }
    }
    return bitmap
}

/**
 * Crisp, quiet-zone-padded QR code renderer inside a Mochi G2 rounded white plate so scanners
 * read reliably across Light, Dark, and OLED themes without external QR image dependencies.
 */
@Composable
internal fun PluginQrCodeCanvas(
    qrUrl: String,
    modifier: Modifier = Modifier,
    plateSize: Dp = 216.dp,
    quietZoneModules: Int = DEFAULT_QR_QUIET_ZONE_MODULES,
    dimmed: Boolean = false,
    overlayContent: (@Composable () -> Unit)? = null,
) {
    val matrix = remember(qrUrl) {
        runCatching { QrCodeMatrixEncoder.encode(qrUrl) }.getOrNull()
    }
    val colors = AmTheme.colors
    val plateShape = remember { MochiRoundedRectangle(24.dp) }
    val borderColor = if (colors.isDark) {
        Color.White.copy(alpha = 0.14f)
    } else {
        colors.separatorHairline.copy(alpha = 0.55f)
    }

    Box(
        modifier = modifier
            .size(plateSize)
            .clip(plateShape)
            .background(Color.White, plateShape)
            .border(width = 0.75.dp, color = borderColor, shape = plateShape),
        contentAlignment = Alignment.Center,
    ) {
        if (matrix != null) {
            Canvas(
                modifier = Modifier
                    .size(plateSize)
                    .padding(14.dp),
            ) {
                val totalModules = matrix.size + quietZoneModules * 2
                val modulePx = floor(minOf(size.width, size.height) / totalModules).coerceAtLeast(1f)
                val gridPx = modulePx * matrix.size
                val originX = floor((size.width - gridPx) / 2f)
                val originY = floor((size.height - gridPx) / 2f)
                val darkColor = Color(0xFF111113)
                val moduleSize = Size(modulePx, modulePx)

                for (y in 0 until matrix.size) {
                    val top = originY + y * modulePx
                    for (x in 0 until matrix.size) {
                        if (matrix.isDark(x, y)) {
                            drawRect(
                                color = darkColor,
                                topLeft = Offset(originX + x * modulePx, top),
                                size = moduleSize,
                            )
                        }
                    }
                }
            }
        }

        if (dimmed || overlayContent != null) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Color.Black.copy(alpha = if (dimmed) 0.62f else 0.36f),
                        plateShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                overlayContent?.invoke()
            }
        }
    }
}
