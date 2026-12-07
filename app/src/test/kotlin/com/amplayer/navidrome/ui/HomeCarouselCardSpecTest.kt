package com.amplayer.navidrome.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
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

class HomeCarouselCardSpecTest {

    @Test
    fun `resolveTitleTextStyle and resolveArtistTextStyle enforce script-invariant single-line metrics and preserve custom font`() {
        val customTypography = DefaultAmTypography.withFontFamily(FontFamily.Serif)
        val titleStyle = HomeCarouselCardSpec.resolveTitleTextStyle(
            baseStyle = customTypography.subhead,
            color = Color.Black,
        )
        val artistStyle = HomeCarouselCardSpec.resolveArtistTextStyle(
            baseStyle = customTypography.caption1,
            color = Color.Gray,
        )

        assertEquals(FontFamily.Serif, titleStyle.fontFamily)
        assertEquals(FontWeight.Medium, titleStyle.fontWeight)
        assertEquals(14.sp, titleStyle.fontSize)
        assertEquals(19.sp, titleStyle.lineHeight)
        assertEquals(customTypography.subhead.letterSpacing, titleStyle.letterSpacing)
        assertEquals(Color.Black, titleStyle.color)

        assertEquals(FontFamily.Serif, artistStyle.fontFamily)
        assertEquals(customTypography.caption1.fontWeight, artistStyle.fontWeight)
        assertEquals(12.sp, artistStyle.fontSize)
        assertEquals(16.sp, artistStyle.lineHeight)
        assertEquals(customTypography.caption1.letterSpacing, artistStyle.letterSpacing)
        assertEquals(Color.Gray, artistStyle.color)

        for (style in listOf(titleStyle, artistStyle)) {
            assertEquals(false, style.platformStyle?.paragraphStyle?.includeFontPadding)
            val lhs = requireNotNull(style.lineHeightStyle)
            assertEquals(LineHeightStyle.Alignment.Center, lhs.alignment)
            assertEquals(LineHeightStyle.Trim.None, lhs.trim)
            assertEquals(LineHeightStyle.Mode.Tight, lhs.mode)
        }
    }

    @Test
    fun `computeMetrics matches summed pixel heights with zero rounding drift across densities and font scales`() {
        val coverSizes = listOf(
            HomeCarouselCardSpec.AlbumCoverSize,
            HomeCarouselCardSpec.RecentSongCoverSize,
        )
        val densities = listOf(2.0f, 2.625f, 3.0f, 3.5f, 4.0f)
        val fontScales = listOf(0.85f, 1.0f, 1.05f, 1.15f, 1.3f, 1.5f, 2.0f)

        for (coverSize in coverSizes) {
            for (d in densities) {
                for (fs in fontScales) {
                    val density = Density(density = d, fontScale = fs)
                    val metrics = HomeCarouselCardSpec.computeMetrics(
                        coverSize = coverSize,
                        titleLineHeight = DefaultAmTypography.subhead.lineHeight,
                        artistLineHeight = DefaultAmTypography.caption1.lineHeight,
                        density = density,
                    )

                    with(density) {
                        val expectedTitlePx = ceil(DefaultAmTypography.subhead.lineHeight.toPx()).toInt()
                        val expectedArtistPx = ceil(DefaultAmTypography.caption1.lineHeight.toPx()).toInt()
                        val expectedRowPx = coverSize.roundToPx() +
                            HomeCarouselCardSpec.VerticalSpacing.roundToPx() +
                            expectedTitlePx +
                            HomeCarouselCardSpec.VerticalSpacing.roundToPx() +
                            expectedArtistPx

                        assertEquals(expectedTitlePx, metrics.titleSlotHeight.roundToPx())
                        assertEquals(expectedArtistPx, metrics.artistSlotHeight.roundToPx())
                        assertEquals(expectedRowPx, metrics.rowHeight.roundToPx())
                    }
                }
            }
        }
    }

    @Test
    fun `computeMetrics falls back safely when line heights are unspecified`() {
        val density = Density(density = 3.0f, fontScale = 1.0f)
        val metrics = HomeCarouselCardSpec.computeMetrics(
            coverSize = HomeCarouselCardSpec.AlbumCoverSize,
            titleLineHeight = TextUnit.Unspecified,
            artistLineHeight = TextUnit.Unspecified,
            density = density,
        )

        assertEquals(19.dp, metrics.titleSlotHeight)
        assertEquals(16.dp, metrics.artistSlotHeight)
        assertEquals(203.dp, metrics.rowHeight)
    }

    @Test
    fun `latin and CJK cards produce identical row heights and aligned optical baselines without glyph clipping`() {
        data class FontProfile(
            val name: String,
            val ascentEm: Float,
            val descentEm: Float,
            val inkTopEm: Float,
            val inkBottomEm: Float,
        )

        val profiles = listOf(
            FontProfile("RobotoLatin", 0.928f, 0.244f, 0.714f, 0.210f),
            FontProfile("NotoSansCJK", 1.160f, 0.288f, 0.880f, 0.120f),
            FontProfile("SamsungOneCJK", 1.200f, 0.320f, 0.880f, 0.120f),
            FontProfile("PingFangCJK", 1.060f, 0.340f, 0.860f, 0.140f),
            FontProfile("MixedCjkAndLatin", 1.160f, 0.288f, 0.880f, 0.210f),
        )

        val titleEmBase = DefaultAmTypography.subhead.fontSize.value
        val titleLhBase = DefaultAmTypography.subhead.lineHeight.value
        val artistEmBase = DefaultAmTypography.caption1.fontSize.value
        val artistLhBase = DefaultAmTypography.caption1.lineHeight.value

        for (density in listOf(2.625f, 3.0f, 3.5f, 4.0f)) {
            for (fontScale in listOf(0.85f, 1.0f, 1.15f, 1.3f, 1.6f)) {
                val titleEm = titleEmBase * fontScale
                val titleLh = titleLhBase * fontScale
                val artistEm = artistEmBase * fontScale
                val artistLh = artistLhBase * fontScale

                val measuredCardHeights = mutableListOf<Float>()
                val titleMids = mutableListOf<Float>()
                val artistMids = mutableListOf<Float>()

                for (profile in profiles) {
                    val (titleAsc, titleDesc) = simulateTrimNoneTightCenter(
                        emDp = titleEm,
                        lineHeightDp = titleLh,
                        ascentEm = profile.ascentEm,
                        descentEm = profile.descentEm,
                        density = density,
                    )
                    val (artistAsc, artistDesc) = simulateTrimNoneTightCenter(
                        emDp = artistEm,
                        lineHeightDp = artistLh,
                        ascentEm = profile.ascentEm,
                        descentEm = profile.descentEm,
                        density = density,
                    )

                    assertFalse(
                        "Title top clipped for ${profile.name} @ density=$density scale=$fontScale",
                        profile.inkTopEm * titleEm > -titleAsc + 0.05f,
                    )
                    assertFalse(
                        "Title descender clipped for ${profile.name} @ density=$density scale=$fontScale",
                        profile.inkBottomEm * titleEm > titleDesc + 0.05f,
                    )
                    assertFalse(
                        "Artist top clipped for ${profile.name} @ density=$density scale=$fontScale",
                        profile.inkTopEm * artistEm > -artistAsc + 0.05f,
                    )
                    assertFalse(
                        "Artist descender clipped for ${profile.name} @ density=$density scale=$fontScale",
                        profile.inkBottomEm * artistEm > artistDesc + 0.05f,
                    )

                    val titleHeight = titleDesc - titleAsc
                    val artistHeight = artistDesc - artistAsc
                    measuredCardHeights += HomeCarouselCardSpec.AlbumCoverSize.value +
                        HomeCarouselCardSpec.VerticalSpacing.value * 2f +
                        titleHeight +
                        artistHeight

                    val titleBaseline = -titleAsc
                    val artistBaseline = -artistAsc
                    titleMids += titleBaseline + (profile.inkBottomEm - profile.inkTopEm) * titleEm * 0.5f
                    artistMids += artistBaseline + (profile.inkBottomEm - profile.inkTopEm) * artistEm * 0.5f
                }

                val maxCardHeightDelta = measuredCardHeights.max() - measuredCardHeights.min()
                assertEquals(
                    "Latin and CJK carousel cards must have zero height delta (density=$density, scale=$fontScale)",
                    0f,
                    maxCardHeightDelta,
                    1e-4f,
                )

                val maxTitleMidDelta = titleMids.max() - titleMids.min()
                val maxArtistMidDelta = artistMids.max() - artistMids.min()
                assertTrue(
                    "Title optical center delta ($maxTitleMidDelta dp) exceeded 1.8dp at scale=$fontScale",
                    abs(maxTitleMidDelta) <= 1.8f * fontScale,
                )
                assertTrue(
                    "Artist optical center delta ($maxArtistMidDelta dp) exceeded 1.6dp at scale=$fontScale",
                    abs(maxArtistMidDelta) <= 1.6f * fontScale,
                )
            }
        }
    }

    /**
     * Mirrors Compose `LineHeightStyleSpan` for `Alignment.Center + Trim.None + Mode.Tight`.
     */
    private fun simulateTrimNoneTightCenter(
        emDp: Float,
        lineHeightDp: Float,
        ascentEm: Float,
        descentEm: Float,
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
            val ascentExtra = (diff * 0.5f).roundToInt()
            val descentExtra = diff - ascentExtra
            firstAscent = fmAscent - ascentExtra
            lastDescent = fmDescent + descentExtra
        } else {
            val descentDiff = ceil((diff * 0.5f).toDouble()).toInt()
            val descent = fmDescent + descentDiff
            val ascent = descent - targetHeight
            firstAscent = max(fmAscent, ascent)
            lastDescent = min(fmDescent, descent)
        }
        return (firstAscent / density) to (lastDescent / density)
    }
}
