package com.amplayer.navidrome.core.miniplayer

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.theme.DefaultAmTypography
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerChromeTypographyTest {

    @Test
    fun `resolveTitleTextStyle and resolveArtistTextStyle enforce tight single-line metrics and preserve custom font`() {
        val customTypography = DefaultAmTypography.withFontFamily(FontFamily.Serif)
        val titleStyle = MiniPlayerChromeSpec.resolveTitleTextStyle(customTypography.subhead)
        val artistStyle = MiniPlayerChromeSpec.resolveArtistTextStyle(customTypography.caption1)

        // Preserves custom font family and theme letter spacing
        assertEquals(FontFamily.Serif, titleStyle.fontFamily)
        assertEquals(customTypography.subhead.letterSpacing, titleStyle.letterSpacing)
        assertEquals(FontFamily.Serif, artistStyle.fontFamily)
        assertEquals(customTypography.caption1.letterSpacing, artistStyle.letterSpacing)

        // Exact typography ramp tokens
        assertEquals(FontWeight.SemiBold, titleStyle.fontWeight)
        assertEquals(MiniPlayerChromeSpec.TITLE_FONT_SIZE_SP.sp, titleStyle.fontSize)
        assertEquals(MiniPlayerChromeSpec.TITLE_LINE_HEIGHT_SP.sp, titleStyle.lineHeight)
        assertEquals(FontWeight.Normal, artistStyle.fontWeight)
        assertEquals(MiniPlayerChromeSpec.ARTIST_FONT_SIZE_SP.sp, artistStyle.fontSize)
        assertEquals(MiniPlayerChromeSpec.ARTIST_LINE_HEIGHT_SP.sp, artistStyle.lineHeight)

        // Explicit includeFontPadding = false and Mode.Tight + Trim.Both so single-line BasicText
        // enforces lineHeight on tall CJK fallback fonts rather than no-oping under LineHeightStyle.Default
        for (style in listOf(titleStyle, artistStyle)) {
            assertEquals(false, style.platformStyle?.paragraphStyle?.includeFontPadding)
            val lhs = requireNotNull(style.lineHeightStyle)
            assertEquals(LineHeightStyle.Mode.Tight, lhs.mode)
            assertEquals(LineHeightStyle.Trim.Both, lhs.trim)
            assertEquals(
                LineHeightStyle.Alignment(topRatio = MiniPlayerChromeSpec.LINE_HEIGHT_TOP_RATIO),
                lhs.alignment,
            )
        }
    }

    @Test
    fun `resolveTextFontScale bounds extreme system font scales and guards non-finite inputs`() {
        assertEquals(0.85f, MiniPlayerChromeSpec.resolveTextFontScale(0.50f), 1e-5f)
        assertEquals(0.85f, MiniPlayerChromeSpec.resolveTextFontScale(0.85f), 1e-5f)
        assertEquals(1.00f, MiniPlayerChromeSpec.resolveTextFontScale(1.00f), 1e-5f)
        assertEquals(1.10f, MiniPlayerChromeSpec.resolveTextFontScale(1.10f), 1e-5f)
        assertEquals(1.15f, MiniPlayerChromeSpec.resolveTextFontScale(1.15f), 1e-5f)
        assertEquals(1.15f, MiniPlayerChromeSpec.resolveTextFontScale(1.30f), 1e-5f)
        assertEquals(1.15f, MiniPlayerChromeSpec.resolveTextFontScale(2.00f), 1e-5f)

        assertEquals(1.00f, MiniPlayerChromeSpec.resolveTextFontScale(0f), 1e-5f)
        assertEquals(1.00f, MiniPlayerChromeSpec.resolveTextFontScale(-1.2f), 1e-5f)
        assertEquals(1.00f, MiniPlayerChromeSpec.resolveTextFontScale(Float.NaN), 1e-5f)
        assertEquals(1.00f, MiniPlayerChromeSpec.resolveTextFontScale(Float.POSITIVE_INFINITY), 1e-5f)
        assertEquals(1.00f, MiniPlayerChromeSpec.resolveTextFontScale(Float.NEGATIVE_INFINITY), 1e-5f)
    }

    @Test
    fun `nominal text stack aligns with 30dp cover at 1x and keeps balanced clearance in 44dp capsule at high font scales`() {
        val standardTwoLine = MiniPlayerChromeSpec.computeNominalTextStackHeightDp(
            systemFontScale = 1.0f,
            showArtist = true,
        )
        assertEquals(MiniPlayerChromeSpec.ARTWORK_SIZE_DP, standardTwoLine, 0.5f)

        for (scale in listOf(0.75f, 0.85f, 1.0f, 1.15f, 1.30f, 1.50f, 2.0f)) {
            val twoLineHeight = MiniPlayerChromeSpec.computeNominalTextStackHeightDp(
                systemFontScale = scale,
                showArtist = true,
            )
            val singleLineHeight = MiniPlayerChromeSpec.computeNominalTextStackHeightDp(
                systemFontScale = scale,
                showArtist = false,
            )
            val twoLineClearanceEachSide = (MiniPlayerChromeSpec.COMPACT_BAR_HEIGHT_DP - twoLineHeight) * 0.5f
            assertTrue(
                "Two-line text stack ($twoLineHeight dp at scale=$scale) must keep >= 4.5dp clearance per side inside 44dp capsule",
                twoLineClearanceEachSide >= 4.5f,
            )
            assertTrue(
                "Single-line text height ($singleLineHeight dp at scale=$scale) must stay strictly below two-line height",
                singleLineHeight > 0f && singleLineHeight < twoLineHeight,
            )
        }
    }

    @Test
    fun `tight line height centers CJK and English descender text without clipping across densities and font scales`() {
        data class FontProfile(
            val name: String,
            val ascentEm: Float,
            val descentEm: Float,
            val inkTopEm: Float,
            val inkBottomEm: Float,
            val maxAsymmetryDp: Float,
        )

        val profiles = listOf(
            FontProfile("NotoSansCJK", 1.160f, 0.288f, 0.880f, 0.120f, maxAsymmetryDp = 1.2f),
            FontProfile("SamsungOneCJK", 1.200f, 0.320f, 0.880f, 0.120f, maxAsymmetryDp = 1.2f),
            FontProfile("PingFangCJK", 1.060f, 0.340f, 0.860f, 0.140f, maxAsymmetryDp = 1.8f),
            FontProfile("RobotoEnglishDescenders", 0.928f, 0.244f, 0.714f, 0.210f, maxAsymmetryDp = 3.2f),
            FontProfile("RobotoEnglishUppercase", 0.928f, 0.244f, 0.714f, 0.000f, maxAsymmetryDp = 0.5f),
            FontProfile("MixedCjkAndLatinDescenders", 1.160f, 0.288f, 0.880f, 0.210f, maxAsymmetryDp = 1.5f),
        )

        val barHeightDp = MiniPlayerChromeSpec.COMPACT_BAR_HEIGHT_DP
        val topRatio = MiniPlayerChromeSpec.LINE_HEIGHT_TOP_RATIO

        for (density in listOf(2.0f, 2.625f, 3.0f, 3.5f, 4.0f)) {
            for (sysScale in listOf(0.85f, 1.0f, 1.30f, 1.80f)) {
                val effScale = MiniPlayerChromeSpec.resolveTextFontScale(sysScale)
                for (profile in profiles) {
                    val titleEm = MiniPlayerChromeSpec.TITLE_FONT_SIZE_SP * effScale
                    val titleLh = MiniPlayerChromeSpec.TITLE_LINE_HEIGHT_SP * effScale
                    val artistEm = MiniPlayerChromeSpec.ARTIST_FONT_SIZE_SP * effScale
                    val artistLh = MiniPlayerChromeSpec.ARTIST_LINE_HEIGHT_SP * effScale

                    val (titleAsc, titleDesc) = simulateTightTrimBoth(
                        emDp = titleEm,
                        lineHeightDp = titleLh,
                        ascentEm = profile.ascentEm,
                        descentEm = profile.descentEm,
                        topRatio = topRatio,
                        density = density,
                    )
                    val (artistAsc, artistDesc) = simulateTightTrimBoth(
                        emDp = artistEm,
                        lineHeightDp = artistLh,
                        ascentEm = profile.ascentEm,
                        descentEm = profile.descentEm,
                        topRatio = topRatio,
                        density = density,
                    )

                    // Zero glyph clipping inside each line's clip=true marquee viewport
                    assertFalse(
                        "Title top clipped for ${profile.name} @ density=$density scale=$sysScale",
                        profile.inkTopEm * titleEm > -titleAsc + 0.05f,
                    )
                    assertFalse(
                        "Title bottom/descender clipped for ${profile.name} @ density=$density scale=$sysScale",
                        profile.inkBottomEm * titleEm > titleDesc + 0.05f,
                    )
                    assertFalse(
                        "Artist top clipped for ${profile.name} @ density=$density scale=$sysScale",
                        profile.inkTopEm * artistEm > -artistAsc + 0.05f,
                    )
                    assertFalse(
                        "Artist bottom/descender clipped for ${profile.name} @ density=$density scale=$sysScale",
                        profile.inkBottomEm * artistEm > artistDesc + 0.05f,
                    )

                    val titleHeight = titleDesc - titleAsc
                    val artistHeight = artistDesc - artistAsc
                    val stackHeight = titleHeight + MiniPlayerChromeSpec.TITLE_ARTIST_GAP_DP + artistHeight
                    assertTrue(
                        "Text stack ($stackHeight dp) must fit cleanly inside 44dp capsule for ${profile.name}",
                        stackHeight <= barHeightDp - 8.5f,
                    )

                    val colTop = (barHeightDp - stackHeight) * 0.5f
                    val titleBaseline = colTop - titleAsc
                    val artistBaseline = colTop + titleHeight + MiniPlayerChromeSpec.TITLE_ARTIST_GAP_DP - artistAsc

                    val topInkMargin = titleBaseline - profile.inkTopEm * titleEm
                    val bottomInkMargin = barHeightDp - (artistBaseline + profile.inkBottomEm * artistEm)
                    val middleInkGap = (artistBaseline - profile.inkTopEm * artistEm) -
                        (titleBaseline + profile.inkBottomEm * titleEm)

                    assertTrue(
                        "Top ink margin ($topInkMargin dp) must keep comfortable capsule clearance (${profile.name}, scale=$sysScale)",
                        topInkMargin >= 5.0f,
                    )
                    val minBottomMargin = if (profile.name.endsWith("CJK")) 5.0f else 4.5f
                    assertTrue(
                        "Bottom ink margin ($bottomInkMargin dp) must stay >= $minBottomMargin dp (${profile.name}, scale=$sysScale)",
                        bottomInkMargin >= minBottomMargin,
                    )
                    assertTrue(
                        "Title-artist optical gap ($middleInkGap dp) must stay tight and non-overlapping (${profile.name}, scale=$sysScale)",
                        middleInkGap in 1.5f..7.5f,
                    )
                    assertTrue(
                        "Top/bottom visual balance delta (${abs(topInkMargin - bottomInkMargin)} dp) exceeded ${profile.maxAsymmetryDp} dp for ${profile.name}",
                        abs(topInkMargin - bottomInkMargin) <= profile.maxAsymmetryDp,
                    )
                }
            }
        }
    }

    /**
     * Mirrors Compose `LineHeightStyleSpan.calculateTargetMetrics` for `Trim.Both + Mode.Tight`.
     */
    private fun simulateTightTrimBoth(
        emDp: Float,
        lineHeightDp: Float,
        ascentEm: Float,
        descentEm: Float,
        topRatio: Float,
        density: Float,
    ): Pair<Float, Float> {
        val fmAscent = -(ascentEm * emDp * density).roundToInt()
        val fmDescent = (descentEm * emDp * density).roundToInt()
        val originHeight = fmDescent - fmAscent
        val targetHeight = ceil((lineHeightDp * density).toDouble()).toInt()
        val diff = targetHeight - originHeight
        val firstAscent: Int
        val lastDescent: Int
        if (diff >= 0) {
            firstAscent = fmAscent
            lastDescent = fmDescent
        } else {
            val descentDiff = ceil((diff * topRatio).toDouble()).toInt()
            val descent = fmDescent + descentDiff
            val ascent = descent - targetHeight
            firstAscent = max(fmAscent, ascent)
            lastDescent = min(fmDescent, descent)
        }
        return (firstAscent / density) to (lastDescent / density)
    }
}
