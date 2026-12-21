package com.amplayer.navidrome.ui.plugin

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import java.util.Base64
import java.util.Locale
import kotlin.math.floor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiTheme

internal const val DEFAULT_QR_QUIET_ZONE_MODULES: Int = 4
internal const val MAX_QR_MATRIX_PAYLOAD_BYTES: Int = 520
internal const val MAX_QR_DATA_URI_BYTES: Int = 2 * 1024 * 1024
private const val MAX_QR_DATA_URI_BASE64_CHARS: Int = 2_800_000
private const val MIN_RASTER_HEADER_BYTES: Int = 12

internal sealed interface QrRenderablePayload {
    val isSavableAsQrImage: Boolean

    data class Matrix(val matrix: QrCodeMatrix) : QrRenderablePayload {
        override val isSavableAsQrImage: Boolean = true
    }

    data class DataImage(
        val mimeType: String,
        val imageBytes: ByteArray,
    ) : QrRenderablePayload {
        override val isSavableAsQrImage: Boolean = true

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is DataImage) return false
            return mimeType == other.mimeType && imageBytes.contentEquals(other.imageBytes)
        }

        override fun hashCode(): Int = 31 * mimeType.hashCode() + imageBytes.contentHashCode()
    }

    data class OversizedContent(
        val rawContent: String,
        val utf8ByteCount: Int,
        val actionableHttpUrl: String?,
    ) : QrRenderablePayload {
        override val isSavableAsQrImage: Boolean = false
    }

    data class InvalidDataImage(val rawContent: String) : QrRenderablePayload {
        override val isSavableAsQrImage: Boolean = false
    }
}

internal fun hasValidQrRasterMagic(bytes: ByteArray): Boolean {
    if (bytes.size < MIN_RASTER_HEADER_BYTES) return false
    if (hasValidPluginIconMagic(bytes)) return true
    // GIF87a / GIF89a
    val isGif = bytes[0] == 'G'.code.toByte() &&
        bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() &&
        bytes[3] == '8'.code.toByte() &&
        (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
        bytes[5] == 'a'.code.toByte()
    if (isGif) return true
    // BMP ("BM") with matching little-endian file length check when >= 14 bytes
    val isBmp = bytes.size >= 14 &&
        bytes[0] == 'B'.code.toByte() &&
        bytes[1] == 'M'.code.toByte()
    return isBmp
}

/**
 * Classifies [rawQrUrl] into a scannable [QrCodeMatrix], an inline `data:image/...;base64,...`
 * raster image, or a structured fallback when content exceeds ISO/IEC 18004 Version 15-L capacity
 * ([MAX_QR_MATRIX_PAYLOAD_BYTES] UTF-8 bytes) or carries malformed image data.
 */
internal fun classifyQrPayload(rawQrUrl: String): QrRenderablePayload {
    val trimmed = rawQrUrl.trim()
    if (trimmed.startsWith("data:image/", ignoreCase = true)) {
        val commaIdx = trimmed.indexOf(',')
        if (commaIdx <= "data:image/".length) {
            return QrRenderablePayload.InvalidDataImage(trimmed)
        }
        val header = trimmed.substring(5, commaIdx).trim()
        val headerTokens = header.split(';').map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        val mimeType = headerTokens.firstOrNull().orEmpty()
        val isBase64 = headerTokens.drop(1).any { it == "base64" }
        if (!isBase64 || !mimeType.startsWith("image/") || mimeType.contains("svg")) {
            return QrRenderablePayload.InvalidDataImage(trimmed)
        }
        val encoded = trimmed.substring(commaIdx + 1).trim()
        if (encoded.isEmpty() || encoded.length > MAX_QR_DATA_URI_BASE64_CHARS) {
            return QrRenderablePayload.InvalidDataImage(trimmed)
        }
        val decoded = runCatching { Base64.getMimeDecoder().decode(encoded) }.getOrNull()
            ?: return QrRenderablePayload.InvalidDataImage(trimmed)
        if (decoded.isEmpty() || decoded.size > MAX_QR_DATA_URI_BYTES || !hasValidQrRasterMagic(decoded)) {
            return QrRenderablePayload.InvalidDataImage(trimmed)
        }
        return QrRenderablePayload.DataImage(mimeType = mimeType, imageBytes = decoded)
    }

    val matrix = runCatching { QrCodeMatrixEncoder.encode(trimmed) }.getOrNull()
    if (matrix != null) {
        return QrRenderablePayload.Matrix(matrix)
    }

    val byteCount = trimmed.encodeToByteArray().size
    val httpUrl = trimmed.takeIf {
        it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
    }
    return QrRenderablePayload.OversizedContent(
        rawContent = trimmed,
        utf8ByteCount = byteCount,
        actionableHttpUrl = httpUrl,
    )
}

/**
 * Renders [qrUrl] into a crisp white-backed [Bitmap] suitable for gallery export and single-phone
 * scanner apps. Supports both ISO/IEC 18004 QR text payloads and `data:image/...;base64,...` bitmaps.
 */
internal fun renderQrCodeToBitmap(
    qrUrl: String,
    quietZoneModules: Int = DEFAULT_QR_QUIET_ZONE_MODULES,
    targetSizePx: Int = 960,
): Bitmap? {
    return when (val classified = classifyQrPayload(qrUrl)) {
        is QrRenderablePayload.Matrix -> renderMatrixToBitmap(
            matrix = classified.matrix,
            quietZoneModules = quietZoneModules,
            targetSizePx = targetSizePx,
        )

        is QrRenderablePayload.DataImage -> renderDataImageToWhiteBackedBitmap(
            imageBytes = classified.imageBytes,
            targetSizePx = targetSizePx,
        )

        is QrRenderablePayload.OversizedContent,
        is QrRenderablePayload.InvalidDataImage,
        -> null
    }
}

private fun renderMatrixToBitmap(
    matrix: QrCodeMatrix,
    quietZoneModules: Int,
    targetSizePx: Int,
): Bitmap {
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

private fun renderDataImageToWhiteBackedBitmap(
    imageBytes: ByteArray,
    targetSizePx: Int,
): Bitmap? {
    val decoded = runCatching {
        BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
    }.getOrNull() ?: return null
    return try {
        val safeTarget = targetSizePx.coerceAtLeast(maxOf(decoded.width, decoded.height, 256))
        val paddingPx = (safeTarget * 0.06f).toInt().coerceAtLeast(16)
        val out = Bitmap.createBitmap(safeTarget, safeTarget, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(out)
        canvas.drawColor(android.graphics.Color.WHITE)
        val paint = Paint().apply {
            isFilterBitmap = decoded.width >= safeTarget / 2
            isAntiAlias = false
        }
        val dst = Rect(paddingPx, paddingPx, safeTarget - paddingPx, safeTarget - paddingPx)
        canvas.drawBitmap(decoded, null, dst, paint)
        out
    } finally {
        decoded.recycle()
    }
}

/**
 * Crisp, quiet-zone-padded QR code renderer inside a Mochi G2 rounded plate so scanners read
 * reliably across Light, Dark, and OLED themes, with direct `data:image/...` decoding and an
 * actionable open/copy fallback for payloads exceeding QR capacity.
 */
@Composable
internal fun PluginQrCodeCanvas(
    qrUrl: String,
    modifier: Modifier = Modifier,
    plateSize: Dp = 216.dp,
    quietZoneModules: Int = DEFAULT_QR_QUIET_ZONE_MODULES,
    dimmed: Boolean = false,
    onOpenOversizedUrl: ((String) -> Unit)? = null,
    onCopyOversizedContent: ((String) -> Unit)? = null,
    overlayContent: (@Composable () -> Unit)? = null,
) {
    val classified = remember(qrUrl) { classifyQrPayload(qrUrl) }
    val colors = AmTheme.colors
    val plateShape = remember { MochiRoundedRectangle(24.dp) }
    val isQrSurface = classified is QrRenderablePayload.Matrix || classified is QrRenderablePayload.DataImage
    val plateBackground = if (isQrSurface) Color.White else colors.surfaceElevated
    val borderColor = if (colors.isDark) {
        Color.White.copy(alpha = 0.14f)
    } else {
        colors.separatorHairline.copy(alpha = 0.55f)
    }

    Box(
        modifier = modifier
            .size(plateSize)
            .clip(plateShape)
            .background(plateBackground, plateShape)
            .border(width = 0.75.dp, color = borderColor, shape = plateShape),
        contentAlignment = Alignment.Center,
    ) {
        when (classified) {
            is QrRenderablePayload.Matrix -> {
                val matrix = classified.matrix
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

            is QrRenderablePayload.DataImage -> {
                val decodedImage by produceState<Pair<ImageBitmap?, Boolean>>(
                    initialValue = null to false,
                    key1 = classified,
                ) {
                    value = withContext(Dispatchers.Default) {
                        val bmp = runSuspendCatching {
                            BitmapFactory.decodeByteArray(classified.imageBytes, 0, classified.imageBytes.size)
                        }.getOrNull()
                        bmp?.asImageBitmap() to true
                    }
                }
                val (bitmap, finished) = decodedImage
                if (bitmap != null) {
                    val filterQuality = if (bitmap.width <= 320) FilterQuality.None else FilterQuality.Low
                    Image(
                        bitmap = bitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        filterQuality = filterQuality,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(14.dp),
                    )
                } else if (finished) {
                    QrFallbackErrorContent()
                }
            }

            is QrRenderablePayload.OversizedContent -> {
                OversizedQrFallbackContent(
                    payload = classified,
                    onOpenUrl = onOpenOversizedUrl,
                    onCopyContent = onCopyOversizedContent,
                )
            }

            is QrRenderablePayload.InvalidDataImage -> {
                QrFallbackErrorContent()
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

@Composable
private fun OversizedQrFallbackContent(
    payload: QrRenderablePayload.OversizedContent,
    onOpenUrl: ((String) -> Unit)?,
    onCopyContent: ((String) -> Unit)?,
) {
    val colors = AmTheme.colors
    val titleText = if (payload.actionableHttpUrl != null) {
        androidx.compose.ui.res.stringResource(com.amplayer.navidrome.R.string.plugin_qr_link_too_large)
    } else {
        androidx.compose.ui.res.stringResource(com.amplayer.navidrome.R.string.plugin_qr_payload_too_large)
    }
    val openLabel = androidx.compose.ui.res.stringResource(com.amplayer.navidrome.R.string.plugin_qr_open_link_action)
    val copyLabel = if (payload.actionableHttpUrl != null) {
        androidx.compose.ui.res.stringResource(com.amplayer.navidrome.R.string.plugin_qr_copy_link_action)
    } else {
        androidx.compose.ui.res.stringResource(com.amplayer.navidrome.R.string.plugin_qr_copy_payload_action)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 16.dp)
            .testTag("plugin_auth_qr_oversized_fallback"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
    ) {
        WeiloMochiIcon(
            spec = WeiloMochiIcons.Link,
            tint = colors.brandPrimary,
            size = 28.dp,
        )
        Text(
            text = titleText,
            style = MochiTheme.textStyles.footnote.copy(
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            ),
            color = colors.labelPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val targetUrl = payload.actionableHttpUrl
        if (targetUrl != null && onOpenUrl != null) {
            WeiloMochiButton(
                onClick = { onOpenUrl(targetUrl) },
                style = MochiButtonStyle.Filled,
                minHeight = 34.dp,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("plugin_auth_qr_open_link_btn"),
            ) {
                Text(
                    text = openLabel,
                    style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onCopyContent != null && payload.rawContent.isNotEmpty()) {
            WeiloMochiButton(
                onClick = { onCopyContent(payload.rawContent) },
                style = MochiButtonStyle.Tonal,
                minHeight = 34.dp,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("plugin_auth_qr_copy_link_btn"),
            ) {
                Text(
                    text = copyLabel,
                    style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun QrFallbackErrorContent() {
    val colors = AmTheme.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .testTag("plugin_auth_qr_invalid_fallback"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        WeiloMochiIcon(
            spec = WeiloMochiIcons.AlertCircle,
            selected = true,
            size = 36.dp,
            tint = colors.destructive,
        )
        Text(
            text = androidx.compose.ui.res.stringResource(com.amplayer.navidrome.R.string.plugin_qr_image_invalid_retry),
            style = MochiTheme.textStyles.footnote.copy(textAlign = TextAlign.Center),
            color = colors.labelSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
