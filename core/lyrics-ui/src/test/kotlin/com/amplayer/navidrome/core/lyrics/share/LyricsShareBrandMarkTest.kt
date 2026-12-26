package com.amplayer.navidrome.core.lyrics.share

import com.amplayer.navidrome.core.model.AppBrand
import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsShareBrandMarkTest {

    @Test
    fun `resolveLyricsShareBrandText splits default WeiloX prefix cleanly`() {
        val resolved = resolveLyricsShareBrandText(AppBrand.NAME)

        assertTrue(resolved.usesLeadingIcon)
        assertEquals("eiloX · Live Lyrics", resolved.trailingText)
        assertEquals("WeiloX · Live Lyrics", resolved.accessibilityLabel)
    }

    @Test
    fun `resolveLyricsShareBrandText handles fallback brands safely`() {
        val otherBrand = resolveLyricsShareBrandText("MeiloX")
        assertFalse(otherBrand.usesLeadingIcon)
        assertEquals("MeiloX · Live Lyrics", otherBrand.trailingText)
        assertEquals("MeiloX · Live Lyrics", otherBrand.accessibilityLabel)

        val blankBrand = resolveLyricsShareBrandText("   ")
        assertFalse(blankBrand.usesLeadingIcon)
        assertEquals("Live Lyrics", blankBrand.trailingText)
        assertEquals("Live Lyrics", blankBrand.accessibilityLabel)

        val singleW = resolveLyricsShareBrandText("W")
        assertTrue(singleW.usesLeadingIcon)
        assertEquals(" · Live Lyrics", singleW.trailingText)
        assertEquals("W · Live Lyrics", singleW.accessibilityLabel)
    }

    @Test
    fun `computeLyricsShareBrandMetrics preserves aspect ratio and baseline alignment`() {
        val textSize = 26f
        val metrics = computeLyricsShareBrandMetrics(textSize)

        assertEquals(0.86f, BRAND_MARK_HEIGHT_RATIO, 1e-4f)
        assertEquals(-0.01f, BRAND_MARK_GAP_RATIO, 1e-4f)
        assertEquals(textSize * BRAND_MARK_HEIGHT_RATIO, metrics.markHeightPx, 1e-4f)
        assertEquals(
            LyricsShareBrandMark.GLYPH_ASPECT_RATIO,
            metrics.markWidthPx / metrics.markHeightPx,
            1e-4f,
        )
        assertEquals(textSize * BRAND_MARK_GAP_RATIO, metrics.gapPx, 1e-4f)
        assertTrue(
            "Optical gap should apply slight negative kerning without overlapping 'e'",
            metrics.gapPx <= 0f && metrics.gapPx > -textSize * 0.05f,
        )
        assertTrue("Effective advance width must remain positive", metrics.markWidthPx + metrics.gapPx > 0f)
        assertEquals(-metrics.markHeightPx, metrics.markTopOffsetFromBaselinePx, 1e-4f)

        val zeroMetrics = computeLyricsShareBrandMetrics(-10f)
        assertEquals(0f, zeroMetrics.markWidthPx, 1e-4f)
        assertEquals(0f, zeroMetrics.markHeightPx, 1e-4f)
        assertEquals(0f, zeroMetrics.gapPx, 1e-4f)
    }

    @Test
    fun `projectPolygons strips adaptive icon padding to exact tight glyph bounds`() {
        val left = 84f
        val top = 920f
        val height = 24f
        val expectedWidth = height * LyricsShareBrandMark.GLYPH_ASPECT_RATIO

        for (isLight in listOf(false, true)) {
            val polygons = LyricsShareBrandMark.projectPolygons(
                left = left,
                top = top,
                heightPx = height,
                isLight = isLight,
            )
            assertEquals("Default 8MAN-W2 icon has 5 vector paths", 5, polygons.size)

            var minX = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            for (polygon in polygons) {
                assertTrue("Each polygon needs at least 3 vertices", polygon.vertexCount >= 3)
                assertEquals("Opaque fill expected", 0xFF, (polygon.colorArgb ushr 24) and 0xFF)
                var i = 0
                while (i < polygon.coordinates.size) {
                    val x = polygon.coordinates[i]
                    val y = polygon.coordinates[i + 1]
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                    i += 2
                }
            }
            assertEquals(left, minX, 1e-3f)
            assertEquals(left + expectedWidth, maxX, 1e-3f)
            assertEquals(top, minY, 1e-3f)
            assertEquals(top + height, maxY, 1e-3f)
        }

        assertTrue(LyricsShareBrandMark.projectPolygons(0f, 0f, 0f, isLight = false).isEmpty())
        assertTrue(LyricsShareBrandMark.projectPolygons(0f, 0f, -5f, isLight = true).isEmpty())
    }

    @Test
    fun `theme palettes preserve crimson brand colors and deepen silver on light cards`() {
        val darkPalette = LyricsShareBrandMark.resolvePalette(isLight = false)
        val lightPalette = LyricsShareBrandMark.resolvePalette(isLight = true)

        assertEquals(5, darkPalette.size)
        assertEquals(5, lightPalette.size)
        assertEquals(0xFFCF3D3D.toInt(), darkPalette[0])
        assertEquals(0xFFCF3D3D.toInt(), lightPalette[0])
        assertEquals(0xFFAD3E3E.toInt(), darkPalette[3])
        assertEquals(0xFFAD3E3E.toInt(), lightPalette[3])

        val darkSilverLuma = luminance(darkPalette[2])
        val lightSilverLuma = luminance(lightPalette[2])
        assertTrue(
            "Light theme silver highlight should be deeper than dark theme for crisp legibility",
            lightSilverLuma < darkSilverLuma,
        )
    }

    @Test
    fun `rasterized brand mark produces non-zero pixels and distinct colors on light and dark themes`() {
        val heightPx = 64f
        val widthPx = ceil(heightPx * LyricsShareBrandMark.GLYPH_ASPECT_RATIO).toInt()
        val heightInt = ceil(heightPx).toInt()

        for (isLight in listOf(false, true)) {
            val pixels = IntArray(widthPx * heightInt)
            val polygons = LyricsShareBrandMark.projectPolygons(
                left = 0f,
                top = 0f,
                heightPx = heightPx,
                isLight = isLight,
            )
            for (polygon in polygons) {
                for (y in 0 until heightInt) {
                    val py = y + 0.5f
                    for (x in 0 until widthPx) {
                        val px = x + 0.5f
                        if (isPointInPolygon(px, py, polygon.coordinates)) {
                            pixels[y * widthPx + x] = polygon.colorArgb
                        }
                    }
                }
            }

            var nonZeroPixels = 0
            val seenColors = HashSet<Int>()
            for (argb in pixels) {
                if ((argb ushr 24) != 0) {
                    nonZeroPixels++
                    seenColors.add(argb)
                }
            }

            val totalPixels = widthPx * heightInt
            assertTrue("Rendered glyph must draw non-zero pixels (isLight=$isLight)", nonZeroPixels > totalPixels * 0.25)
            assertTrue("Rendered glyph must retain negative space (isLight=$isLight)", nonZeroPixels < totalPixels * 0.90)
            val expectedPalette = LyricsShareBrandMark.resolvePalette(isLight).toSet()
            assertTrue(
                "Rendered pixels must contain all distinct palette colors (isLight=$isLight, seen=${seenColors.size})",
                seenColors.containsAll(expectedPalette),
            )
        }
    }

    @Test
    fun `renderLyricsShareBrandFooter emits 5 vector polygons and positioned trailing text`() {
        val emittedPolygons = mutableListOf<ProjectedBrandPolygon>()
        var drawnText: String? = null
        var drawnX = Float.NaN
        var drawnY = Float.NaN

        renderLyricsShareBrandFooter(
            startX = 84f,
            baselineY = 1000f,
            textSizePx = 26f,
            isLight = false,
            brandName = AppBrand.NAME,
            onPolygon = { emittedPolygons.add(it) },
            onText = { text, x, y ->
                drawnText = text
                drawnX = x
                drawnY = y
            },
        )

        val expectedMetrics = computeLyricsShareBrandMetrics(26f)
        assertEquals(5, emittedPolygons.size)
        assertEquals("eiloX · Live Lyrics", drawnText)
        assertEquals(84f + expectedMetrics.markWidthPx + expectedMetrics.gapPx, drawnX, 1e-4f)
        assertEquals(1000f, drawnY, 1e-4f)

        // Fallback brand without leading 'W' skips icon paths and draws full text at startX.
        emittedPolygons.clear()
        renderLyricsShareBrandFooter(
            startX = 84f,
            baselineY = 1000f,
            textSizePx = 26f,
            isLight = true,
            brandName = "MeiloX",
            onPolygon = { emittedPolygons.add(it) },
            onText = { text, x, y ->
                drawnText = text
                drawnX = x
                drawnY = y
            },
        )
        assertEquals(0, emittedPolygons.size)
        assertEquals("MeiloX · Live Lyrics", drawnText)
        assertEquals(84f, drawnX, 1e-4f)
    }

    private fun isPointInPolygon(px: Float, py: Float, coords: FloatArray): Boolean {
        val n = coords.size / 2
        if (n < 3) return false
        var inside = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = coords[i * 2]
            val yi = coords[i * 2 + 1]
            val xj = coords[j * 2]
            val yj = coords[j * 2 + 1]
            val intersects = ((yi > py) != (yj > py)) &&
                (px < (xj - xi) * (py - yi) / (yj - yi) + xi)
            if (intersects) inside = !inside
            j = i
        }
        return inside
    }

    private fun luminance(argb: Int): Double {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }
}
