package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.persistentListOf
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

    @Test
    fun `inactive floating button has no circular background and uses translucent white glyph tint`() {
        val style = LyricsFloatingActionMath.resolveButtonStyle(active = false)
        assertFalse(style.showCircularBacking)
        assertEquals(0f, style.containerColor.alpha, 1e-5f)
        // RGB stays white even at alpha 0 so active<->inactive spring transitions never flash dark grey.
        assertEquals(Color.White.red, style.containerColor.red, 1e-5f)
        assertEquals(Color.White.green, style.containerColor.green, 1e-5f)
        assertEquals(Color.White.blue, style.containerColor.blue, 1e-5f)
        // Icon tint is clean translucent white matching bottom-dock inactive lyrics/queue icons.
        assertEquals(Color.White.red, style.iconTint.red, 1e-5f)
        assertEquals(Color.White.green, style.iconTint.green, 1e-5f)
        assertEquals(Color.White.blue, style.iconTint.blue, 1e-5f)
        assertTrue(style.iconTint.alpha in 0.55f..0.72f)
    }

    @Test
    fun `active floating button renders white filled circular backing with inverted dark glyph tint`() {
        val style = LyricsFloatingActionMath.resolveButtonStyle(active = true)
        assertTrue(style.showCircularBacking)
        assertEquals(Color.White.red, style.containerColor.red, 1e-5f)
        assertEquals(Color.White.green, style.containerColor.green, 1e-5f)
        assertEquals(Color.White.blue, style.containerColor.blue, 1e-5f)
        assertTrue(style.containerColor.alpha >= 0.72f)
        // Inverted dark ink on white disc provides crisp contrast.
        assertTrue(style.iconTint.red < 0.25f)
        assertTrue(style.iconTint.green < 0.25f)
        assertTrue(style.iconTint.blue < 0.25f)
        assertTrue(style.iconTint.alpha >= 0.85f)
    }

    @Test
    fun `resolveButtonsVisibility shows only buttons backed by non-blank lyrics annotations`() {
        val serverId = ServerId("srv-lyrics-test")

        // Null or empty lyrics -> neither button shown
        val nullVis = LyricsFloatingActionMath.resolveButtonsVisibility(track = null)
        assertFalse(nullVis.showTranslationButton)
        assertFalse(nullVis.showRomanizationButton)
        assertFalse(nullVis.hasAnyButton)

        val emptyTrack = LyricsTrack(
            songId = "s-empty",
            serverId = serverId,
            lines = persistentListOf(),
            source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
        )
        val emptyVis = LyricsFloatingActionMath.resolveButtonsVisibility(emptyTrack)
        assertFalse(emptyVis.showTranslationButton)
        assertFalse(emptyVis.showRomanizationButton)
        assertFalse(emptyVis.hasAnyButton)

        // Plain lyrics without translation or pronunciation -> neither button shown
        val plainTrack = LyricsTrack(
            songId = "s-plain",
            serverId = serverId,
            lines = persistentListOf(
                LyricLine(startTimeMs = 1_000L, text = "Hello world"),
                LyricLine(startTimeMs = 2_000L, text = "Second line"),
            ),
            source = LyricsSource.LRCLIB,
        )
        val plainVis = LyricsFloatingActionMath.resolveButtonsVisibility(plainTrack)
        assertFalse(plainVis.showTranslationButton)
        assertFalse(plainVis.showRomanizationButton)
        assertFalse(plainVis.hasAnyButton)

        // Blank / whitespace-only translation & romanization treated as absent
        val blankTrack = LyricsTrack(
            songId = "s-blank",
            serverId = serverId,
            lines = persistentListOf(
                LyricLine(startTimeMs = 1_000L, text = "Line 1", translation = "", romanization = "   "),
                LyricLine(startTimeMs = 2_000L, text = "Line 2", translation = "\t\n ", romanization = "\n"),
            ),
            source = LyricsSource.EMBEDDED_TAG,
        )
        val blankVis = LyricsFloatingActionMath.resolveButtonsVisibility(blankTrack)
        assertFalse(blankVis.showTranslationButton)
        assertFalse(blankVis.showRomanizationButton)
        assertFalse(blankVis.hasAnyButton)

        // Translation only -> show only translation button
        val translationOnlyTrack = LyricsTrack(
            songId = "s-trans",
            serverId = serverId,
            lines = persistentListOf(
                LyricLine(startTimeMs = 1_000L, text = "Hello", translation = "你好"),
                LyricLine(startTimeMs = 2_000L, text = "World", translation = null, romanization = "  "),
            ),
            source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
        )
        val transVis = LyricsFloatingActionMath.resolveButtonsVisibility(translationOnlyTrack)
        assertTrue(transVis.showTranslationButton)
        assertFalse(transVis.showRomanizationButton)
        assertTrue(transVis.hasAnyButton)

        // Pronunciation / romanization only -> show only pronunciation button
        val romanOnlyTrack = LyricsTrack(
            songId = "s-roman",
            serverId = serverId,
            lines = persistentListOf(
                LyricLine(startTimeMs = 1_000L, text = "最後のキスは", translation = "  ", romanization = "saigo no kisu wa"),
            ),
            source = LyricsSource.AMLL_TTML_DB,
        )
        val romanVis = LyricsFloatingActionMath.resolveButtonsVisibility(romanOnlyTrack)
        assertFalse(romanVis.showTranslationButton)
        assertTrue(romanVis.showRomanizationButton)
        assertTrue(romanVis.hasAnyButton)

        // Both present (even on different lines) -> show both buttons
        val bothTrack = LyricsTrack(
            songId = "s-both",
            serverId = serverId,
            lines = persistentListOf(
                LyricLine(startTimeMs = 1_000L, text = "Line 1", translation = "第一行"),
                LyricLine(startTimeMs = 2_000L, text = "Line 2", romanization = "dai ni gyou"),
            ),
            source = LyricsSource.AMLL_TTML_DB,
        )
        val bothVis = LyricsFloatingActionMath.resolveButtonsVisibility(bothTrack)
        assertTrue(bothVis.showTranslationButton)
        assertTrue(bothVis.showRomanizationButton)
        assertTrue(bothVis.hasAnyButton)

        // Flag overload respects hasLyricsTrack=false even if stale channel flags are true
        val noTrackFlagVis = LyricsFloatingActionMath.resolveButtonsVisibility(
            hasLyricsTrack = false,
            hasTranslation = true,
            hasRomanization = true,
        )
        assertFalse(noTrackFlagVis.showTranslationButton)
        assertFalse(noTrackFlagVis.showRomanizationButton)
        assertFalse(noTrackFlagVis.hasAnyButton)
    }

    @Test
    fun `isPointInsideFloatingButtons ignores hidden button bounds so lower-half tap works`() {
        val leftBounds = Rect(left = 78f, top = 1200f, right = 192f, bottom = 1314f)
        val rightBounds = Rect(left = 888f, top = 1200f, right = 1002f, bottom = 1314f)

        // Translation hidden (null bounds), pronunciation visible
        assertFalse(
            LyricsFloatingActionMath.isPointInsideFloatingButtons(
                point = Offset(135f, 1257f),
                alpha = 1f,
                translationBounds = null,
                romanizationBounds = rightBounds,
                slopPx = 24f,
            ),
        )
        assertTrue(
            LyricsFloatingActionMath.isPointInsideFloatingButtons(
                point = Offset(945f, 1257f),
                alpha = 1f,
                translationBounds = null,
                romanizationBounds = rightBounds,
                slopPx = 24f,
            ),
        )

        // Both hidden (null bounds)
        assertFalse(
            LyricsFloatingActionMath.isPointInsideFloatingButtons(
                point = Offset(135f, 1257f),
                alpha = 1f,
                translationBounds = null,
                romanizationBounds = null,
                slopPx = 24f,
            ),
        )
        assertFalse(
            LyricsFloatingActionMath.isPointInsideFloatingButtons(
                point = Offset(945f, 1257f),
                alpha = 1f,
                translationBounds = null,
                romanizationBounds = null,
                slopPx = 24f,
            ),
        )
        // Pronunciation hidden, translation visible
        assertTrue(
            LyricsFloatingActionMath.isPointInsideFloatingButtons(
                point = Offset(135f, 1257f),
                alpha = 1f,
                translationBounds = leftBounds,
                romanizationBounds = null,
                slopPx = 24f,
            ),
        )
    }

    @Test
    fun `isInteractive distinguishes visible controls from immersive hidden alpha`() {
        assertFalse(LyricsFloatingActionMath.isInteractive(0f))
        assertFalse(LyricsFloatingActionMath.isInteractive(LyricsFloatingActionMath.INTERACTIVE_ALPHA_THRESHOLD))
        assertTrue(LyricsFloatingActionMath.isInteractive(LyricsFloatingActionMath.INTERACTIVE_ALPHA_THRESHOLD + 0.01f))
        assertTrue(LyricsFloatingActionMath.isInteractive(1f))
        assertFalse(LyricsFloatingActionMath.isInteractive(Float.NaN))
    }
}
