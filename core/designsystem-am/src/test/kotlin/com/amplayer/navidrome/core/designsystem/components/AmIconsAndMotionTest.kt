package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmIconsAndMotionTest {

    private val allPublicIcons: Map<String, ImageVector> = mapOf(
        "Play" to AmIcons.Play,
        "Pause" to AmIcons.Pause,
        "SkipNext" to AmIcons.SkipNext,
        "SkipPrevious" to AmIcons.SkipPrevious,
        "ChevronLeft" to AmIcons.ChevronLeft,
        "ChevronRight" to AmIcons.ChevronRight,
        "ListenNow" to AmIcons.ListenNow,
        "Library" to AmIcons.Library,
        "Search" to AmIcons.Search,
        "MusicNote" to AmIcons.MusicNote,
        "Shuffle" to AmIcons.Shuffle,
        "Repeat" to AmIcons.Repeat,
        "RepeatOne" to AmIcons.RepeatOne,
        "Infinity" to AmIcons.Infinity,
        "Plus" to AmIcons.Plus,
        "Minus" to AmIcons.Minus,
        "Close" to AmIcons.Close,
        "StarFilled" to AmIcons.StarFilled,
        "StarOutline" to AmIcons.StarOutline,
        "MoreHorizontal" to AmIcons.MoreHorizontal,
        "QueueList" to AmIcons.QueueList,
        "LyricsBubble" to AmIcons.LyricsBubble,
        "LyricsBubbleFilled" to AmIcons.LyricsBubbleFilled,
        "InfoCircle" to AmIcons.InfoCircle,
        "VolumeLow" to AmIcons.VolumeLow,
        "VolumeHigh" to AmIcons.VolumeHigh,
        "DragHandle" to AmIcons.DragHandle,
        "AudioTune" to AmIcons.AudioTune,
        "Lossless" to AmIcons.Lossless,
        "Share" to AmIcons.Share,
    )

    @Test
    fun `all 30 AmIcons use 24x24 viewport and rounded SF Semibold-Bold strokes`() {
        assertEquals(30, allPublicIcons.size)

        allPublicIcons.forEach { (key, icon) ->
            assertEquals("$key viewportWidth", 24f, icon.viewportWidth, 1e-4f)
            assertEquals("$key viewportHeight", 24f, icon.viewportHeight, 1e-4f)
            val paths = collectPaths(icon.root)
            assertTrue("$key must contain at least one path", paths.isNotEmpty())

            paths.forEachIndexed { idx, path ->
                assertTrue("$key path[$idx] must have pathData", path.pathData.isNotEmpty())
                if (path.stroke != null) {
                    assertEquals("$key path[$idx] must use StrokeCap.Round", StrokeCap.Round, path.strokeLineCap)
                    assertEquals("$key path[$idx] must use StrokeJoin.Round", StrokeJoin.Round, path.strokeLineJoin)
                    when {
                        key == "RepeatOne" && idx == 1 -> assertTrue(
                            "RepeatOne inner '1' stroke should be bold >= 2.15f",
                            path.strokeLineWidth in 2.15f..2.55f,
                        )
                        else -> assertTrue(
                            "$key path[$idx] stroke ${path.strokeLineWidth} must be in SF Semibold-Bold 2.55..2.75",
                            path.strokeLineWidth in 2.55f..2.75f,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `ChevronLeft and ChevronRight share exact 2_75f stroke weight and symmetry`() {
        val left = collectPaths(AmIcons.ChevronLeft.root).single()
        val right = collectPaths(AmIcons.ChevronRight.root).single()
        assertEquals(2.75f, left.strokeLineWidth, 1e-4f)
        assertEquals(2.75f, right.strokeLineWidth, 1e-4f)
        assertEquals(left.pathData.size, right.pathData.size)
    }

    @Test
    fun `Search keeps bold 2_75f stroke within the 30-icon contract`() {
        assertEquals(30, allPublicIcons.size)
        assertEquals(24f, AmIcons.Search.viewportWidth, 1e-4f)
        assertEquals(24f, AmIcons.Search.viewportHeight, 1e-4f)

        val searchPaths = collectPaths(AmIcons.Search.root)
        assertTrue("Search icon must keep its lens and handle stroke", searchPaths.isNotEmpty())
        searchPaths.forEach { path ->
            assertNotNull("Search paths must be stroked", path.stroke)
            assertEquals(2.75f, path.strokeLineWidth, 1e-4f)
        }
    }

    @Test
    fun `new icons LyricsBubbleFilled, RepeatOne, Close, Minus expose exact expected structures`() {
        val filledBubble = collectPaths(AmIcons.LyricsBubbleFilled.root).single()
        assertEquals(PathFillType.EvenOdd, filledBubble.pathFillType)
        assertTrue(filledBubble.fill != null)

        val repeatPaths = collectPaths(AmIcons.Repeat.root)
        val repeatOnePaths = collectPaths(AmIcons.RepeatOne.root)
        assertEquals(1, repeatPaths.size)
        assertEquals(2, repeatOnePaths.size)
        assertEquals(repeatPaths[0].pathData, repeatOnePaths[0].pathData)

        val closePath = collectPaths(AmIcons.Close.root).single()
        assertEquals(2.7f, closePath.strokeLineWidth, 1e-4f)

        val minusPath = collectPaths(AmIcons.Minus.root).single()
        assertEquals(2.75f, minusPath.strokeLineWidth, 1e-4f)
    }

    @Test
    fun `Lossless and LosslessBadge render filled Apple Music 150x79 triple-wave geometry`() {
        val squareLossless = collectPaths(AmIcons.Lossless.root).single()
        assertEquals(24f, AmIcons.Lossless.viewportWidth, 1e-4f)
        assertEquals(24f, AmIcons.Lossless.viewportHeight, 1e-4f)
        assertEquals(PathFillType.EvenOdd, squareLossless.pathFillType)
        assertNotNull(squareLossless.fill)
        assertNull(squareLossless.stroke)

        val badgeLossless = collectPaths(AmIcons.LosslessBadge.root).single()
        assertEquals(150f, AmIcons.LosslessBadge.viewportWidth, 1e-4f)
        assertEquals(79f, AmIcons.LosslessBadge.viewportHeight, 1e-4f)
        assertEquals(PathFillType.EvenOdd, badgeLossless.pathFillType)
        assertNotNull(badgeLossless.fill)
        assertNull(badgeLossless.stroke)
        assertEquals(squareLossless.pathData.size, badgeLossless.pathData.size)
        assertEquals(3, badgeLossless.pathData.count { it is androidx.compose.ui.graphics.vector.PathNode.Close })
        assertTrue(badgeLossless.pathData.size >= 70)
    }

    @Test
    fun `AmSkipRibbonIcon resting triangle geometry aligns exactly with SkipNext and SkipPrevious`() {
        assertEquals(13.20f, AmIcons.SKIP_TRIANGLE_HEIGHT, 1e-4f)
        assertEquals(1.30f, AmIcons.SKIP_TRIANGLE_CORNER_RADIUS, 1e-4f)
        assertEquals(AmIcons.SKIP_TRIANGLE_WIDTH / 24f, AmIcons.SKIP_RIBBON_SPACING_FRACTION, 1e-6f)

        val rest = AmSkipRibbonMath.sample(0f)
        val leftOffsetViewport = (rest.moving.position - 0.5f) * AmIcons.SKIP_RIBBON_SPACING_FRACTION * 24f
        val rightOffsetViewport = (rest.exiting.position - 0.5f) * AmIcons.SKIP_RIBBON_SPACING_FRACTION * 24f
        assertEquals(-AmIcons.SKIP_TRIANGLE_WIDTH / 2f, leftOffsetViewport, 1e-4f)
        assertEquals(+AmIcons.SKIP_TRIANGLE_WIDTH / 2f, rightOffsetViewport, 1e-4f)

        assertTrue(collectPaths(AmIcons.SkipTriangle.root).isNotEmpty())
        assertTrue(collectPaths(AmIcons.SkipNext.root).isNotEmpty())
        assertTrue(collectPaths(AmIcons.SkipPrevious.root).isNotEmpty())
        assertTrue(PLAY_OPTICAL_OFFSET_FRACTION in 0.02f..0.05f)
    }

    @Test
    fun `MoreHorizontal uses three solid filled dots and Share uses bold stroke matching siblings`() {
        val morePath = collectPaths(AmIcons.MoreHorizontal.root).single()
        assertNotNull("MoreHorizontal dots must be solid-filled", morePath.fill)
        assertNull("MoreHorizontal dots must have no hollow outline stroke", morePath.stroke)
        assertEquals(
            "MoreHorizontal must contain exactly 3 closed dot subpaths",
            3,
            morePath.pathData.count { it is androidx.compose.ui.graphics.vector.PathNode.Close },
        )

        val sharePath = collectPaths(AmIcons.Share.root).single()
        assertNotNull("Share path must be stroked", sharePath.stroke)
        assertNull("Share path must not be filled", sharePath.fill)
        assertEquals(2.7f, sharePath.strokeLineWidth, 1e-4f)
        assertEquals(StrokeCap.Round, sharePath.strokeLineCap)
        assertEquals(StrokeJoin.Round, sharePath.strokeLineJoin)
    }

    private fun collectPaths(group: VectorGroup): List<VectorPath> {
        val result = mutableListOf<VectorPath>()
        for (i in 0 until group.size) {
            when (val node = group[i]) {
                is VectorPath -> result += node
                is VectorGroup -> result += collectPaths(node)
            }
        }
        return result
    }
}
