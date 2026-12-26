package com.amplayer.navidrome.core.lyrics.share

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.lyrics.ui.R
import com.amplayer.navidrome.core.model.AppBrand
import com.amplayer.navidrome.core.model.LyricLine
import kotlinx.collections.immutable.ImmutableList

/**
 * Visual color theme for exported Apple Music lyric share poster cards.
 */
@Immutable
enum class LyricsShareCardTheme(
    val label: String,
    @param:StringRes val labelRes: Int,
) {
    FLUID_DARK("Fluid Dark", R.string.lyrics_share_theme_fluid_dark),
    FLUID_LIGHT("Fluid Light", R.string.lyrics_share_theme_fluid_light),
    OBSIDIAN("Obsidian", R.string.lyrics_share_theme_obsidian),
}

/**
 * Immutable model describing the contents and theme of a shareable lyric poster card.
 */
@Immutable
data class LyricsShareCardModel(
    val songTitle: String,
    val artistName: String,
    val albumTitle: String? = null,
    val selectedLines: ImmutableList<LyricLine>,
    val includeTranslation: Boolean = true,
    val theme: LyricsShareCardTheme = LyricsShareCardTheme.FLUID_DARK,
    val palette: ArtworkPalette = ArtworkPalette.DefaultStandard,
)

/**
 * Resolved Android [Typeface] pair used by [LyricsShareCardRenderer] when rasterizing
 * share poster bitmaps on an offscreen [Canvas].
 */
@Immutable
data class LyricsShareCardTypefaces(
    val regular: Typeface,
    val bold: Typeface,
) {
    companion object {
        fun systemDefault(): LyricsShareCardTypefaces = LyricsShareCardTypefaces(
            regular = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
            bold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
        )
    }
}

/**
 * Pure resolution helper for regular/bold share-card fonts with safe fallback to defaults.
 */
internal fun <T> resolveShareCardFontPair(
    hasCustomFont: Boolean,
    resolveRegular: () -> T?,
    resolveBold: () -> T?,
    defaultRegular: () -> T,
    defaultBold: () -> T,
): Pair<T, T> {
    if (!hasCustomFont) {
        return defaultRegular() to defaultBold()
    }
    val regular = runCatching { resolveRegular() }.getOrNull()
    val bold = runCatching { resolveBold() }.getOrNull()
    return (regular ?: defaultRegular()) to (bold ?: regular ?: defaultBold())
}

/**
 * Resolves the active Compose [customFontFamily] into Android [Typeface] instances for
 * offscreen [Canvas] rendering, falling back to system sans-serif when unset or unavailable.
 */
internal fun resolveLyricsShareCardTypefaces(
    customFontFamily: FontFamily?,
    fontFamilyResolver: FontFamily.Resolver,
): LyricsShareCardTypefaces {
    val (regular, bold) = resolveShareCardFontPair(
        hasCustomFont = customFontFamily != null,
        resolveRegular = {
            fontFamilyResolver.resolve(
                fontFamily = customFontFamily,
                fontWeight = FontWeight.Normal,
                fontStyle = FontStyle.Normal,
                fontSynthesis = FontSynthesis.All,
            ).value as? Typeface
        },
        resolveBold = {
            fontFamilyResolver.resolve(
                fontFamily = customFontFamily,
                fontWeight = FontWeight.Bold,
                fontStyle = FontStyle.Normal,
                fontSynthesis = FontSynthesis.All,
            ).value as? Typeface
        },
        defaultRegular = { Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL) },
        defaultBold = { Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) },
    )
    return LyricsShareCardTypefaces(regular = regular, bold = bold)
}

/**
 * Offscreen high-resolution PNG poster renderer for Apple Music style lyric share cards.
 */
object LyricsShareCardRenderer {

    private const val CARD_WIDTH_PX: Int = 1080
    private const val CARD_PADDING_PX: Float = 84f
    private const val CORNER_RADIUS_PX: Float = 56f

    fun renderCardBitmap(
        model: LyricsShareCardModel,
        coverBitmap: Bitmap? = null,
        widthPx: Int = CARD_WIDTH_PX,
        typefaces: LyricsShareCardTypefaces = LyricsShareCardTypefaces.systemDefault(),
    ): Bitmap {
        val scale = widthPx / CARD_WIDTH_PX.toFloat()
        val pad = CARD_PADDING_PX * scale
        val contentWidth = (widthPx - pad * 2f).toInt().coerceAtLeast(100)

        val isLight = model.theme == LyricsShareCardTheme.FLUID_LIGHT
        val primaryTextColor = if (isLight) 0xFF121216.toInt() else 0xF7FFFFFF.toInt()
        val secondaryTextColor = if (isLight) 0xB3121216.toInt() else 0xB8FFFFFF.toInt()
        val footerTextColor = if (isLight) 0x80121216.toInt() else 0x80FFFFFF.toInt()

        val lyricPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = primaryTextColor
            textSize = 56f * scale
            typeface = typefaces.bold
        }
        val translationPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = secondaryTextColor
            textSize = 32f * scale
            typeface = typefaces.regular
        }

        val lineLayouts = model.selectedLines.map { line ->
            val main = StaticLayout.Builder
                .obtain(line.text, 0, line.text.length, lyricPaint, contentWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(10f * scale, 1.05f)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .build()
            val trans = if (model.includeTranslation && !line.translation.isNullOrBlank()) {
                StaticLayout.Builder
                    .obtain(line.translation!!, 0, line.translation!!.length, translationPaint, contentWidth)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(6f * scale, 1.0f)
                    .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                    .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                    .build()
            } else {
                null
            }
            main to trans
        }

        val headerHeight = 148f * scale
        val headerGap = 64f * scale
        val lineGap = 34f * scale
        val transGap = 10f * scale
        val footerHeight = 76f * scale

        var bodyHeight = 0f
        for ((main, trans) in lineLayouts) {
            bodyHeight += main.height + lineGap + (trans?.let { transGap + it.height } ?: 0f)
        }
        val totalHeight = (pad * 2f + headerHeight + headerGap + bodyHeight + footerHeight)
            .toInt()
            .coerceAtLeast((widthPx * 0.9f).toInt())

        val bitmap = Bitmap.createBitmap(widthPx, totalHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cardRect = RectF(0f, 0f, widthPx.toFloat(), totalHeight.toFloat())
        val clipPath = Path().apply {
            addRoundRect(cardRect, CORNER_RADIUS_PX * scale, CORNER_RADIUS_PX * scale, Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(clipPath)

        drawFluidBackdrop(canvas, cardRect, model)
        drawHeader(
            canvas = canvas,
            pad = pad,
            widthPx = widthPx,
            scale = scale,
            coverBitmap = coverBitmap,
            model = model,
            primaryColor = primaryTextColor,
            secondaryColor = secondaryTextColor,
            isLight = isLight,
            typefaces = typefaces,
        )

        var cursorY = pad + headerHeight + headerGap
        for ((main, trans) in lineLayouts) {
            canvas.save()
            canvas.translate(pad, cursorY)
            main.draw(canvas)
            cursorY += main.height
            if (trans != null) {
                canvas.translate(0f, main.height + transGap)
                trans.draw(canvas)
                cursorY += transGap + trans.height
            }
            canvas.restore()
            cursorY += lineGap
        }

        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = footerTextColor
            textSize = 26f * scale
            typeface = typefaces.bold
        }
        drawLyricsShareBrandFooter(
            canvas = canvas,
            startX = pad,
            baselineY = totalHeight - pad + 12f * scale,
            textPaint = footerPaint,
            isLight = isLight,
            brandName = AppBrand.NAME,
        )
        canvas.restore()
        return bitmap
    }

    private fun drawHeader(
        canvas: Canvas,
        pad: Float,
        widthPx: Int,
        scale: Float,
        coverBitmap: Bitmap?,
        model: LyricsShareCardModel,
        primaryColor: Int,
        secondaryColor: Int,
        isLight: Boolean,
        typefaces: LyricsShareCardTypefaces,
    ) {
        val artSize = 132f * scale
        val artRect = RectF(pad, pad, pad + artSize, pad + artSize)
        val radiusPx = 22f * scale
        val artPath = Path().apply { addRoundRect(artRect, radiusPx, radiusPx, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(artPath)
        if (coverBitmap != null) {
            canvas.drawBitmap(coverBitmap, null, artRect, Paint(Paint.FILTER_BITMAP_FLAG))
        } else {
            canvas.drawRect(artRect, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (isLight) 0x22000000 else 0x26FFFFFF
            })
        }
        canvas.restore()
        canvas.drawRoundRect(artRect, radiusPx, radiusPx, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = if (isLight) 0x1F000000 else 0x2EFFFFFF
        })

        val textLeft = artRect.right + 28f * scale
        val titleWidth = (widthPx - pad - textLeft).toInt().coerceAtLeast(80)
        val titleLayout = StaticLayout.Builder
            .obtain(model.songTitle, 0, model.songTitle.length, TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = primaryColor
                textSize = 40f * scale
                typeface = typefaces.bold
            }, titleWidth).setMaxLines(1).build()
        val artistLayout = StaticLayout.Builder
            .obtain(model.artistName, 0, model.artistName.length, TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = secondaryColor
                textSize = 30f * scale
                typeface = typefaces.regular
            }, titleWidth).setMaxLines(1).build()

        val headerTextTop = pad + (artSize - (titleLayout.height + 8f * scale + artistLayout.height)) * 0.5f
        canvas.save()
        canvas.translate(textLeft, headerTextTop)
        titleLayout.draw(canvas)
        canvas.translate(0f, titleLayout.height + 8f * scale)
        artistLayout.draw(canvas)
        canvas.restore()
    }

    private fun drawFluidBackdrop(canvas: Canvas, rect: RectF, model: LyricsShareCardModel) {
        val anchors = model.palette.fluidAnchors
        val c0 = anchors.getOrElse(0) { Color(0xFF2B1D26) }
        val c1 = anchors.getOrElse(1) { Color(0xFF1F1C2A) }
        val c2 = anchors.getOrElse(2) { Color(0xFF332028) }
        val colors = when (model.theme) {
            LyricsShareCardTheme.FLUID_DARK -> intArrayOf(c0.toArgb(), c1.toArgb(), c2.toArgb())
            LyricsShareCardTheme.FLUID_LIGHT -> intArrayOf(
                blendWithWhite(c0, 0.80f),
                blendWithWhite(c1, 0.86f),
                blendWithWhite(c2, 0.78f),
            )
            LyricsShareCardTheme.OBSIDIAN -> intArrayOf(0xFF141418.toInt(), 0xFF0A0A0D.toInt(), 0xFF18181E.toInt())
        }
        canvas.drawRect(rect, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, rect.width(), rect.height(), colors, null, Shader.TileMode.CLAMP)
        })
        val bloomColor = when (model.theme) {
            LyricsShareCardTheme.FLUID_LIGHT -> blendWithWhite(c2, 0.55f)
            LyricsShareCardTheme.OBSIDIAN -> 0x33FFFFFF
            LyricsShareCardTheme.FLUID_DARK -> (c2.toArgb() and 0x00FFFFFF) or 0x66000000
        }
        canvas.drawRect(rect, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                rect.width() * 0.82f, rect.height() * 0.18f, rect.width() * 0.72f,
                intArrayOf(bloomColor, 0x00000000), null, Shader.TileMode.CLAMP,
            )
        })
    }

    private fun blendWithWhite(color: Color, whiteRatio: Float): Int {
        val r = (color.red * (1f - whiteRatio) + whiteRatio).coerceIn(0f, 1f)
        val g = (color.green * (1f - whiteRatio) + whiteRatio).coerceIn(0f, 1f)
        val b = (color.blue * (1f - whiteRatio) + whiteRatio).coerceIn(0f, 1f)
        return Color(r, g, b, 1f).toArgb()
    }
}
