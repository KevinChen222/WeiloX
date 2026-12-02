package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsFloatingActionControlsTest {

    @Test
    fun `sanitizeAlpha clamps out of range and rejects non finite values`() {
        assertEquals(0f, LyricsFloatingActionMath.sanitizeAlpha(0f), 1e-5f)
        assertEquals(0.45f, LyricsFloatingActionMath.sanitizeAlpha(0.45f), 1e-5f)
        assertEquals(1f, LyricsFloatingActionMath.sanitizeAlpha(1f), 1e-5f)
        assertEquals(0f, LyricsFloatingActionMath.sanitizeAlpha(-0.25f), 1e-5f)
        assertEquals(1f, LyricsFloatingActionMath.sanitizeAlpha(1.8f), 1e-5f)
        assertEquals(0f, LyricsFloatingActionMath.sanitizeAlpha(Float.NaN), 1e-5f)
        assertEquals(0f, LyricsFloatingActionMath.sanitizeAlpha(Float.POSITIVE_INFINITY), 1e-5f)
        assertEquals(0f, LyricsFloatingActionMath.sanitizeAlpha(Float.NEGATIVE_INFINITY), 1e-5f)
    }

    @Test
    fun `isInteractive disables taps when hidden or below alpha threshold`() {
        assertFalse(LyricsFloatingActionMath.isInteractive(0f))
        assertFalse(LyricsFloatingActionMath.isInteractive(LyricsFloatingActionMath.INTERACTIVE_ALPHA_THRESHOLD))
        assertFalse(LyricsFloatingActionMath.isInteractive(-1f))
        assertFalse(LyricsFloatingActionMath.isInteractive(Float.NaN))

        assertTrue(LyricsFloatingActionMath.isInteractive(LyricsFloatingActionMath.INTERACTIVE_ALPHA_THRESHOLD + 0.001f))
        assertTrue(LyricsFloatingActionMath.isInteractive(0.5f))
        assertTrue(LyricsFloatingActionMath.isInteractive(1f))
    }

    @Test
    fun `isPointInsideFloatingButtons excludes visible buttons and allows hidden or gap taps`() {
        val leftBounds = Rect(left = 78f, top = 1200f, right = 192f, bottom = 1314f)
        val rightBounds = Rect(left = 888f, top = 1200f, right = 1002f, bottom = 1314f)
        val slopPx = 24f

        // Direct hits & within slop while visible -> excluded from lower-half tap auto-hide
        assertTrue(
            LyricsFloatingActionMath.isPointInsideFloatingButtons(
                point = Offset(135f, 1257f),
                alpha = 1f,
                translationBounds = leftBounds,
                romanizationBounds = rightBounds,
                slopPx = slopPx,
            ),
        )
        assertTrue(
            LyricsFloatingActionMath.isPointInsideFloatingButtons(
                point = Offset(945f, 1257f),
                alpha = 0.4f,
                translationBounds = leftBounds,
                romanizationBounds = rightBounds,
                slopPx = slopPx,
            ),
        )
        assertTrue(
            LyricsFloatingActionMath.isPointInsideFloatingButtons(
                point = Offset(60f, 1257f),
                alpha = 1f,
                translationBounds = leftBounds,
                romanizationBounds = rightBounds,
                slopPx = slopPx,
            ),
        )

        // Center gap between left & right buttons -> NOT excluded (lower-half tap still works)
        assertFalse(
            LyricsFloatingActionMath.isPointInsideFloatingButtons(
                point = Offset(540f, 1257f),
                alpha = 1f,
                translationBounds = leftBounds,
                romanizationBounds = rightBounds,
                slopPx = slopPx,
            ),
        )

        // Hidden overlay -> NEVER blocks lower-half tap to reveal controls
        assertFalse(
            LyricsFloatingActionMath.isPointInsideFloatingButtons(
                point = Offset(135f, 1257f),
                alpha = 0f,
                translationBounds = leftBounds,
                romanizationBounds = rightBounds,
                slopPx = slopPx,
            ),
        )
        assertFalse(
            LyricsFloatingActionMath.isPointInsideFloatingButtons(
                point = Offset(945f, 1257f),
                alpha = LyricsFloatingActionMath.INTERACTIVE_ALPHA_THRESHOLD,
                translationBounds = leftBounds,
                romanizationBounds = rightBounds,
                slopPx = slopPx,
            ),
        )

        // Negative/NaN slop handled safely
        assertTrue(
            LyricsFloatingActionMath.isPointInsideFloatingButtons(
                point = Offset(135f, 1257f),
                alpha = 1f,
                translationBounds = leftBounds,
                romanizationBounds = rightBounds,
                slopPx = Float.NaN,
            ),
        )
    }

    @Test
    fun `floating button geometry tokens stay symmetrical and well proportioned`() {
        assertTrue(LyricsFloatingActionMath.FLOATING_BUTTON_SIZE_DP in 36f..42f)
        assertTrue(
            "Icon size must fit comfortably inside circular disc",
            LyricsFloatingActionMath.FLOATING_ICON_SIZE_DP < LyricsFloatingActionMath.FLOATING_BUTTON_SIZE_DP,
        )
        assertTrue(LyricsFloatingActionMath.FLOATING_HORIZONTAL_PADDING_DP > 0f)
        assertTrue(LyricsFloatingActionMath.FLOATING_DEFAULT_BOTTOM_PADDING_DP >= 0f)
    }
}
