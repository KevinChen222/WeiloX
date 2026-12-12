package com.amplayer.navidrome.ui.plugin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import java.io.File
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ui.feice.mochi.shape.MochiRoundedRectangle

internal const val MAX_PLUGIN_ICON_BYTES: Int = 128 * 1024
private const val MAX_PLUGIN_ICON_BASE64_CHARS: Int = 200_000
private const val MIN_PLUGIN_ICON_BYTES: Int = 12

internal sealed interface PluginIconSource {
    data class FilePath(val path: String) : PluginIconSource
    data class EncodedBytes(val base64: String) : PluginIconSource
    data object Fallback : PluginIconSource
}

/**
 * Resolves the highest-priority icon input for [PluginIconBadge].
 *
 * Permission warnings always take precedence so security cues are never obscured by a custom icon.
 * Otherwise an extracted on-disk [iconFilePath] takes precedence over preview [iconBase64].
 */
internal fun resolvePluginIconSource(
    iconFilePath: String?,
    iconBase64: String?,
    hasPermissionWarning: Boolean = false,
): PluginIconSource {
    if (hasPermissionWarning) return PluginIconSource.Fallback
    val cleanPath = iconFilePath?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanPath != null) return PluginIconSource.FilePath(cleanPath)
    val cleanBase64 = iconBase64?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanBase64 != null) return PluginIconSource.EncodedBytes(cleanBase64)
    return PluginIconSource.Fallback
}

/**
 * Validates that [bytes] begin with a supported raster image header (PNG, WebP, or JPEG).
 * SVG, XML, HTML, and arbitrary binary blobs are rejected.
 */
internal fun hasValidPluginIconMagic(bytes: ByteArray): Boolean {
    if (bytes.size < MIN_PLUGIN_ICON_BYTES) return false
    // PNG: 89 50 4E 47 0D 0A 1A 0A
    val isPng = bytes[0] == 0x89.toByte() &&
        bytes[1] == 0x50.toByte() &&
        bytes[2] == 0x4E.toByte() &&
        bytes[3] == 0x47.toByte() &&
        bytes[4] == 0x0D.toByte() &&
        bytes[5] == 0x0A.toByte() &&
        bytes[6] == 0x1A.toByte() &&
        bytes[7] == 0x0A.toByte()
    if (isPng) return true

    // JPEG: FF D8 FF
    val isJpeg = bytes[0] == 0xFF.toByte() &&
        bytes[1] == 0xD8.toByte() &&
        bytes[2] == 0xFF.toByte()
    if (isJpeg) return true

    // WebP: RIFF....WEBP
    val isWebp = bytes[0] == 'R'.code.toByte() &&
        bytes[1] == 'I'.code.toByte() &&
        bytes[2] == 'F'.code.toByte() &&
        bytes[3] == 'F'.code.toByte() &&
        bytes[8] == 'W'.code.toByte() &&
        bytes[9] == 'E'.code.toByte() &&
        bytes[10] == 'B'.code.toByte() &&
        bytes[11] == 'P'.code.toByte()
    return isWebp
}

/**
 * Decodes a Base64-encoded raster plugin icon (`<= 128 KiB`, PNG/WebP/JPEG only).
 * Returns `null` for blank, malformed, oversized, or non-raster payloads so the badge falls back cleanly.
 */
internal fun decodePluginIconBase64(rawBase64: String?): ByteArray? {
    val trimmed = rawBase64?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val payload = if (trimmed.startsWith("data:", ignoreCase = true)) {
        val comma = trimmed.indexOf(',')
        if (comma < 0) return null
        trimmed.substring(comma + 1).trim()
    } else {
        trimmed
    }
    if (payload.isEmpty() || payload.length > MAX_PLUGIN_ICON_BASE64_CHARS) return null
    val decoded = runCatching { Base64.getMimeDecoder().decode(payload) }.getOrNull() ?: return null
    if (decoded.size !in MIN_PLUGIN_ICON_BYTES..MAX_PLUGIN_ICON_BYTES) return null
    return decoded.takeIf(::hasValidPluginIconMagic)
}

/**
 * Reusable Mochi G2 rounded plugin icon badge.
 *
 * Renders a plugin's bundled `icon.png` / `icon.webp` / `icon.jpg` asynchronously off the main
 * thread via Coil 3 with G2 continuous rounded corners and a hairline border, falling back
 * seamlessly to WeiloX's Mochi puzzle / enhancer / warning icon when no custom icon is available
 * or when image loading fails.
 */
@Composable
internal fun PluginIconBadge(
    iconFilePath: String? = null,
    iconBase64: String? = null,
    size: Dp = 32.dp,
    cornerRadius: Dp = (size * 0.25f).coerceIn(6.dp, 14.dp),
    isEnhancer: Boolean = false,
    enabled: Boolean = true,
    hasPermissionWarning: Boolean = false,
    cacheKeyToken: String? = null,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val shape = remember(cornerRadius) { MochiRoundedRectangle(cornerRadius) }
    val source = remember(iconFilePath, iconBase64, hasPermissionWarning) {
        resolvePluginIconSource(
            iconFilePath = iconFilePath,
            iconBase64 = iconBase64,
            hasPermissionWarning = hasPermissionWarning,
        )
    }

    val decodedPreviewBytes by produceState<ByteArray?>(initialValue = null, source) {
        value = when (source) {
            is PluginIconSource.EncodedBytes -> withContext(Dispatchers.Default) {
                decodePluginIconBase64(source.base64)
            }
            else -> null
        }
    }

    var customLoaded by remember(source, cacheKeyToken) { mutableStateOf(false) }
    var customFailed by remember(source, cacheKeyToken) { mutableStateOf(false) }

    val imageRequest = remember(context, source, decodedPreviewBytes, cacheKeyToken, customFailed) {
        if (customFailed) {
            null
        } else {
            when (source) {
                is PluginIconSource.FilePath -> ImageRequest.Builder(context)
                    .data(File(source.path))
                    .memoryCacheKey("plugin_icon:${source.path}:${cacheKeyToken.orEmpty()}")
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .crossfade(false)
                    .build()

                is PluginIconSource.EncodedBytes -> decodedPreviewBytes?.let { bytes ->
                    ImageRequest.Builder(context)
                        .data(bytes)
                        .memoryCachePolicy(CachePolicy.DISABLED)
                        .diskCachePolicy(CachePolicy.DISABLED)
                        .crossfade(false)
                        .build()
                }

                PluginIconSource.Fallback -> null
            }
        }
    }

    val fallbackBg = when {
        hasPermissionWarning -> colors.brandContainer
        enabled -> colors.brandContainer
        else -> colors.surfaceElevated
    }
    val fallbackTint = when {
        hasPermissionWarning -> colors.brandPrimary
        enabled -> colors.brandPrimary
        else -> colors.labelTertiary
    }
    val fallbackSpec = when {
        hasPermissionWarning -> WeiloMochiIcons.Warning
        isEnhancer -> WeiloMochiIcons.Sparkles
        else -> WeiloMochiIcons.ExtensionPuzzle
    }
    val borderColor = if (customLoaded) colors.artworkBorder else colors.glassBorderHighlight
    val glyphSize = remember(size) { (size * 0.56f).coerceIn(14.dp, 28.dp) }

    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer { alpha = if (enabled) 1f else 0.48f }
            .clip(shape)
            .background(if (customLoaded) colors.surfaceElevated else fallbackBg, shape)
            .drawWithCache {
                val stroke = Stroke(width = 0.5.dp.toPx().coerceAtLeast(1f))
                val outline = shape.createOutline(size = this.size, layoutDirection = layoutDirection, density = this)
                onDrawWithContent {
                    drawContent()
                    drawOutline(
                        outline = outline,
                        color = borderColor,
                        style = stroke,
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (!customLoaded) {
            WeiloMochiIcon(
                spec = fallbackSpec,
                selected = enabled || hasPermissionWarning,
                tint = fallbackTint,
                size = glyphSize,
                contentDescription = contentDescription,
            )
        }
        if (imageRequest != null) {
            AsyncImage(
                model = imageRequest,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onSuccess = { customLoaded = true },
                onError = {
                    customLoaded = false
                    customFailed = true
                },
            )
        }
    }
}
