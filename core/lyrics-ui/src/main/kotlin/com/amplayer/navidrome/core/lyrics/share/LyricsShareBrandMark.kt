package com.amplayer.navidrome.core.lyrics.share

import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path as ComposePath
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.model.AppBrand

internal const val LIVE_LYRICS_BRAND_SEPARATOR: String = " · "
internal const val LIVE_LYRICS_BRAND_TAGLINE: String = "Live Lyrics"
internal const val BRAND_MARK_HEIGHT_RATIO: Float = 0.86f
internal const val BRAND_MARK_GAP_RATIO: Float = -0.01f
internal const val LYRICS_SHARE_BRAND_FOOTER_TAG: String = "lyrics_share_brand_footer"

private const val INLINE_BRAND_MARK_ID: String = "weilox_brand_w"

/**
 * Resolved brand footer text splitting the leading `W` glyph from the trailing text.
 */
internal data class LyricsShareBrandText(
    val usesLeadingIcon: Boolean,
    val trailingText: String,
    val accessibilityLabel: String,
)

/**
 * Optical sizing and baseline placement metrics for the inline brand mark at a given text size.
 */
internal data class LyricsShareBrandMetrics(
    val markWidthPx: Float,
    val markHeightPx: Float,
    val gapPx: Float,
    val markTopOffsetFromBaselinePx: Float,
)

/**
 * Single filled polygon projected into target pixel coordinates with its theme-resolved ARGB fill.
 */
internal data class ProjectedBrandPolygon(
    val colorArgb: Int,
    val coordinates: FloatArray,
) {
    val vertexCount: Int
        get() = coordinates.size / 2
}

/**
 * Single source of truth for the default WeiloX `8MAN-W2` stylized `W` brand mark used across
 * both the Compose share preview card and the offscreen PNG poster renderer.
 *
 * Coordinates are stripped of adaptive-icon outer padding and normalized to the tight glyph
 * bounds so the mark aligns cleanly at cap-height and baseline next to `eiloX`.
 */
internal object LyricsShareBrandMark {

    const val GLYPH_MIN_X: Float = 269.615f
    const val GLYPH_MAX_X: Float = 730.385f
    const val GLYPH_MIN_Y: Float = 307.000f
    const val GLYPH_MAX_Y: Float = 693.000f
    const val GLYPH_WIDTH: Float = GLYPH_MAX_X - GLYPH_MIN_X
    const val GLYPH_HEIGHT: Float = GLYPH_MAX_Y - GLYPH_MIN_Y
    const val GLYPH_ASPECT_RATIO: Float = GLYPH_WIDTH / GLYPH_HEIGHT

    private val DARK_CARD_PALETTE: IntArray = intArrayOf(
        0xFFCF3D3D.toInt(),
        0xFF9B9B9B.toInt(),
        0xFFC9C9C9.toInt(),
        0xFFAD3E3E.toInt(),
        0xFFCF3D3D.toInt(),
    )

    private val LIGHT_CARD_PALETTE: IntArray = intArrayOf(
        0xFFCF3D3D.toInt(),
        0xFF7A7A80.toInt(),
        0xFFA8A8AE.toInt(),
        0xFFAD3E3E.toInt(),
        0xFFCF3D3D.toInt(),
    )

    private val RAW_POLYGONS: Array<FloatArray> = arrayOf(
        floatArrayOf(
            269.615f, 309.000f,
            339.805f, 309.000f,
            368.135f, 410.000f,
            298.965f, 410.000f,
        ),
        floatArrayOf(
            337.895f, 591.920f,
            392.505f, 590.550f,
            462.655f, 308.280f,
            528.435f, 307.000f,
            587.905f, 523.000f,
            518.995f, 523.000f,
            497.395f, 448.870f,
            441.575f, 693.000f,
            367.695f, 693.000f,
        ),
        floatArrayOf(
            462.655f, 308.280f,
            528.435f, 307.000f,
            497.395f, 448.870f,
            441.575f, 693.000f,
            367.695f, 693.000f,
            392.505f, 590.550f,
        ),
        floatArrayOf(
            541.975f, 590.000f,
            595.465f, 590.000f,
            665.565f, 309.800f,
            730.385f, 309.000f,
            644.427f, 689.000f,
            571.460f, 689.000f,
        ),
        floatArrayOf(
            665.565f, 309.800f,
            730.385f, 309.000f,
            644.427f, 689.000f,
            571.460f, 689.000f,
            595.465f, 590.000f,
        ),
    )

    fun resolvePalette(isLight: Boolean): IntArray =
        if (isLight) LIGHT_CARD_PALETTE.copyOf() else DARK_CARD_PALETTE.copyOf()

    fun projectPolygons(
        left: Float,
        top: Float,
        heightPx: Float,
        isLight: Boolean,
    ): List<ProjectedBrandPolygon> {
        if (heightPx <= 0f) return emptyList()
        val scale = heightPx / GLYPH_HEIGHT
        val palette = if (isLight) LIGHT_CARD_PALETTE else DARK_CARD_PALETTE
        return List(RAW_POLYGONS.size) { index ->
            val raw = RAW_POLYGONS[index]
            val projected = FloatArray(raw.size)
            var i = 0
            while (i < raw.size) {
                projected[i] = left + (raw[i] - GLYPH_MIN_X) * scale
                projected[i + 1] = top + (raw[i + 1] - GLYPH_MIN_Y) * scale
                i += 2
            }
            ProjectedBrandPolygon(colorArgb = palette[index], coordinates = projected)
        }
    }
}

internal fun resolveLyricsShareBrandText(
    brandName: String = AppBrand.NAME,
): LyricsShareBrandText {
    val normalized = brandName.trim()
    val fullLabel = if (normalized.isEmpty()) {
        LIVE_LYRICS_BRAND_TAGLINE
    } else {
        "$normalized$LIVE_LYRICS_BRAND_SEPARATOR$LIVE_LYRICS_BRAND_TAGLINE"
    }
    return if (normalized.startsWith("W")) {
        val suffix = normalized.removePrefix("W")
        LyricsShareBrandText(
            usesLeadingIcon = true,
            trailingText = "$suffix$LIVE_LYRICS_BRAND_SEPARATOR$LIVE_LYRICS_BRAND_TAGLINE",
            accessibilityLabel = fullLabel,
        )
    } else {
        LyricsShareBrandText(
            usesLeadingIcon = false,
            trailingText = fullLabel,
            accessibilityLabel = fullLabel,
        )
    }
}

internal fun computeLyricsShareBrandMetrics(textSizePx: Float): LyricsShareBrandMetrics {
    val safeSize = textSizePx.coerceAtLeast(0f)
    val markHeight = safeSize * BRAND_MARK_HEIGHT_RATIO
    val markWidth = markHeight * LyricsShareBrandMark.GLYPH_ASPECT_RATIO
    val gap = if (safeSize == 0f) 0f else safeSize * BRAND_MARK_GAP_RATIO
    return LyricsShareBrandMetrics(
        markWidthPx = markWidth,
        markHeightPx = markHeight,
        gapPx = gap,
        markTopOffsetFromBaselinePx = -markHeight,
    )
}

/**
 * Draws the stylized `W` brand mark onto an Android [AndroidCanvas] inside
 * `[left, left + heightPx * GLYPH_ASPECT_RATIO] x [top, top + heightPx]`.
 */
internal fun drawLyricsShareBrandMarkOnCanvas(
    canvas: AndroidCanvas,
    left: Float,
    top: Float,
    heightPx: Float,
    isLight: Boolean,
) {
    val polygons = LyricsShareBrandMark.projectPolygons(
        left = left,
        top = top,
        heightPx = heightPx,
        isLight = isLight,
    )
    if (polygons.isEmpty()) return
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    val path = AndroidPath()
    for (polygon in polygons) {
        val coords = polygon.coordinates
        if (coords.size < 6) continue
        path.reset()
        path.moveTo(coords[0], coords[1])
        var i = 2
        while (i < coords.size) {
            path.lineTo(coords[i], coords[i + 1])
            i += 2
        }
        path.close()
        paint.color = polygon.colorArgb
        canvas.drawPath(path, paint)
    }
}

/**
 * Pure layout and polygon-emission pipeline for the brand footer, shared by Android [AndroidCanvas]
 * rendering and JVM unit tests.
 */
internal inline fun renderLyricsShareBrandFooter(
    startX: Float,
    baselineY: Float,
    textSizePx: Float,
    isLight: Boolean,
    brandName: String = AppBrand.NAME,
    onPolygon: (ProjectedBrandPolygon) -> Unit,
    onText: (text: String, x: Float, baselineY: Float) -> Unit,
) {
    val brandText = resolveLyricsShareBrandText(brandName)
    if (!brandText.usesLeadingIcon) {
        onText(brandText.trailingText, startX, baselineY)
        return
    }
    val metrics = computeLyricsShareBrandMetrics(textSizePx)
    val polygons = LyricsShareBrandMark.projectPolygons(
        left = startX,
        top = baselineY + metrics.markTopOffsetFromBaselinePx,
        heightPx = metrics.markHeightPx,
        isLight = isLight,
    )
    for (polygon in polygons) {
        onPolygon(polygon)
    }
    val textStartX = startX + metrics.markWidthPx + metrics.gapPx
    onText(brandText.trailingText, textStartX, baselineY)
}

/**
 * Draws the `[W-icon]eiloX · Live Lyrics` footer at `(startX, baselineY)` on an offscreen poster
 * [AndroidCanvas], falling back cleanly to plain text when [brandName] has no leading `W`.
 */
internal fun drawLyricsShareBrandFooter(
    canvas: AndroidCanvas,
    startX: Float,
    baselineY: Float,
    textPaint: Paint,
    isLight: Boolean,
    brandName: String = AppBrand.NAME,
) {
    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    val path = AndroidPath()
    renderLyricsShareBrandFooter(
        startX = startX,
        baselineY = baselineY,
        textSizePx = textPaint.textSize,
        isLight = isLight,
        brandName = brandName,
        onPolygon = { polygon ->
            val coords = polygon.coordinates
            if (coords.size >= 6) {
                path.reset()
                path.moveTo(coords[0], coords[1])
                var i = 2
                while (i < coords.size) {
                    path.lineTo(coords[i], coords[i + 1])
                    i += 2
                }
                path.close()
                fillPaint.color = polygon.colorArgb
                canvas.drawPath(path, fillPaint)
            }
        },
        onText = { text, x, y ->
            canvas.drawText(text, x, y, textPaint)
        },
    )
}

/**
 * Compose brand footer matching [drawLyricsShareBrandFooter] for the live preview card.
 */
@Composable
internal fun LyricsShareBrandFooter(
    isLight: Boolean,
    textColor: Color,
    fontFamily: FontFamily,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 11.sp,
    brandName: String = AppBrand.NAME,
) {
    val brandText = remember(brandName) { resolveLyricsShareBrandText(brandName) }
    val annotated = remember(brandText) {
        buildAnnotatedString {
            if (brandText.usesLeadingIcon) {
                appendInlineContent(INLINE_BRAND_MARK_ID, "W")
            }
            append(brandText.trailingText)
        }
    }
    val inlineContent = remember(isLight, fontSize, brandText.usesLeadingIcon) {
        if (!brandText.usesLeadingIcon) {
            emptyMap()
        } else {
            val metrics = computeLyricsShareBrandMetrics(fontSize.value)
            val slotWidth = (metrics.markWidthPx + metrics.gapPx).coerceAtLeast(0f).sp
            val slotHeight = metrics.markHeightPx.sp
            mapOf(
                INLINE_BRAND_MARK_ID to InlineTextContent(
                    placeholder = Placeholder(
                        width = slotWidth,
                        height = slotHeight,
                        placeholderVerticalAlign = PlaceholderVerticalAlign.AboveBaseline,
                    ),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawWithCache {
                                val cachedPaths = LyricsShareBrandMark.projectPolygons(
                                    left = 0f,
                                    top = 0f,
                                    heightPx = size.height,
                                    isLight = isLight,
                                ).mapNotNull { polygon ->
                                    val coords = polygon.coordinates
                                    if (coords.size < 6) {
                                        null
                                    } else {
                                        val path = ComposePath().apply {
                                            moveTo(coords[0], coords[1])
                                            var i = 2
                                            while (i < coords.size) {
                                                lineTo(coords[i], coords[i + 1])
                                                i += 2
                                            }
                                            close()
                                        }
                                        path to Color(polygon.colorArgb)
                                    }
                                }
                                onDrawBehind {
                                    for (i in cachedPaths.indices) {
                                        val (path, color) = cachedPaths[i]
                                        drawPath(path = path, color = color)
                                    }
                                }
                            },
                    )
                },
            )
        }
    }

    Text(
        text = annotated,
        inlineContent = inlineContent,
        color = textColor,
        fontSize = fontSize,
        fontFamily = fontFamily,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .testTag(LYRICS_SHARE_BRAND_FOOTER_TAG)
            .clearAndSetSemantics {
                contentDescription = brandText.accessibilityLabel
            },
    )
}
