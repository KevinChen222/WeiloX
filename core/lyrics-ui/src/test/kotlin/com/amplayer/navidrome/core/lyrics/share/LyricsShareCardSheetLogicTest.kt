package com.amplayer.navidrome.core.lyrics.share

import com.amplayer.navidrome.core.model.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LyricsShareCardSheetLogicTest {

    // ---- Custom font resolution, switching, fallback, and reset ----

    @Test
    fun `resolveShareCardFontPair uses system defaults when no custom font is active`() {
        var customInvoked = false
        val (regular, bold) = resolveShareCardFontPair(
            hasCustomFont = false,
            resolveRegular = {
                customInvoked = true
                "custom-regular"
            },
            resolveBold = {
                customInvoked = true
                "custom-bold"
            },
            defaultRegular = { "system-regular" },
            defaultBold = { "system-bold" },
        )

        assertFalse("Default path should not invoke custom font resolver", customInvoked)
        assertEquals("system-regular", regular)
        assertEquals("system-bold", bold)
    }

    @Test
    fun `resolveShareCardFontPair applies custom font and immediately reflects switching and reset`() {
        val fontA = resolveShareCardFontPair(
            hasCustomFont = true,
            resolveRegular = { "fontA-regular" },
            resolveBold = { "fontA-bold" },
            defaultRegular = { "system-regular" },
            defaultBold = { "system-bold" },
        )
        assertEquals("fontA-regular" to "fontA-bold", fontA)

        val fontB = resolveShareCardFontPair(
            hasCustomFont = true,
            resolveRegular = { "fontB-regular" },
            resolveBold = { "fontB-bold" },
            defaultRegular = { "system-regular" },
            defaultBold = { "system-bold" },
        )
        assertEquals("fontB-regular" to "fontB-bold", fontB)

        val afterReset = resolveShareCardFontPair(
            hasCustomFont = false,
            resolveRegular = { "fontB-regular" },
            resolveBold = { "fontB-bold" },
            defaultRegular = { "system-regular" },
            defaultBold = { "system-bold" },
        )
        assertEquals("system-regular" to "system-bold", afterReset)
    }

    @Test
    fun `resolveShareCardFontPair falls back gracefully when custom resolver fails or returns null`() {
        val boldMissing = resolveShareCardFontPair(
            hasCustomFont = true,
            resolveRegular = { "custom-regular" },
            resolveBold = { null },
            defaultRegular = { "system-regular" },
            defaultBold = { "system-bold" },
        )
        assertEquals("custom-regular" to "custom-regular", boldMissing)

        val bothThrow = resolveShareCardFontPair(
            hasCustomFont = true,
            resolveRegular = { error("corrupt regular") },
            resolveBold = { error("corrupt bold") },
            defaultRegular = { "system-regular" },
            defaultBold = { "system-bold" },
        )
        assertEquals("system-regular" to "system-bold", bothThrow)
    }

    // ---- Exact long-pressed lyric index mapping (no text-matching) ----

    @Test
    fun `resolveInitialSelectableLineIndex distinguishes duplicate lyric text by exact index`() {
        val trackLines = listOf(
            LyricLine(startTimeMs = 0L, text = ""), // interlude
            LyricLine(startTimeMs = 1_000L, text = "Repeated chorus"),
            LyricLine(startTimeMs = 2_000L, text = "Verse one"),
            LyricLine(startTimeMs = 3_000L, text = "   "),
            LyricLine(startTimeMs = 4_000L, text = "Repeated chorus"),
            LyricLine(startTimeMs = 5_000L, text = "Bridge"),
            LyricLine(startTimeMs = 6_000L, text = "Repeated chorus"),
        )
        val selectable = trackLines.filter(::isSelectableShareLine)
        assertEquals(5, selectable.size)

        // First occurrence at track index 1 -> selectable index 0
        val first = resolveInitialSelectableLineIndex(trackLines, initialTrackLineIndex = 1)
        assertEquals(0, first)
        assertEquals(1_000L, selectable[first].startTimeMs)

        // Second occurrence at track index 4 -> selectable index 2 (NOT 0, NOT 4)
        val second = resolveInitialSelectableLineIndex(trackLines, initialTrackLineIndex = 4)
        assertEquals(2, second)
        assertEquals(4_000L, selectable[second].startTimeMs)

        // Third occurrence at track index 6 -> selectable index 4
        val third = resolveInitialSelectableLineIndex(trackLines, initialTrackLineIndex = 6)
        assertEquals(4, third)
        assertEquals(6_000L, selectable[third].startTimeMs)
    }

    @Test
    fun `resolveInitialSelectableLineIndex handles interludes blank lines and boundaries`() {
        val trackLines = listOf(
            LyricLine(startTimeMs = 0L, text = ""),
            LyricLine(startTimeMs = 1_000L, text = "Line A"),
            LyricLine(startTimeMs = 2_000L, text = ""),
            LyricLine(startTimeMs = 3_000L, text = "Line B"),
            LyricLine(startTimeMs = 4_000L, text = ""),
        )

        // Null or negative defaults to first selectable line
        assertEquals(0, resolveInitialSelectableLineIndex(trackLines, null))
        assertEquals(0, resolveInitialSelectableLineIndex(trackLines, -3))

        // Leading interlude -> first selectable line
        assertEquals(0, resolveInitialSelectableLineIndex(trackLines, 0))
        // Middle interlude -> next selectable line ("Line B" at selectable index 1)
        assertEquals(1, resolveInitialSelectableLineIndex(trackLines, 2))
        // Trailing interlude or out-of-bounds -> last selectable line
        assertEquals(1, resolveInitialSelectableLineIndex(trackLines, 4))
        assertEquals(1, resolveInitialSelectableLineIndex(trackLines, 99))

        // Empty or all-interlude tracks return -1
        assertEquals(-1, resolveInitialSelectableLineIndex(emptyList(), 0))
        assertEquals(
            -1,
            resolveInitialSelectableLineIndex(
                listOf(
                    LyricLine(startTimeMs = 0L, text = ""),
                    LyricLine(startTimeMs = 1_000L, text = "   "),
                ),
                0,
            ),
        )
    }

    // ---- Auto-scroll target computation ----

    @Test
    fun `computeInitialSelectorScrollIndex keeps context line above target and clamps edges`() {
        assertEquals(0, computeInitialSelectorScrollIndex(targetIndex = -1, itemCount = 10))
        assertEquals(0, computeInitialSelectorScrollIndex(targetIndex = 0, itemCount = 10))
        assertEquals(0, computeInitialSelectorScrollIndex(targetIndex = 1, itemCount = 10))
        assertEquals(14, computeInitialSelectorScrollIndex(targetIndex = 15, itemCount = 30))
        assertEquals(28, computeInitialSelectorScrollIndex(targetIndex = 29, itemCount = 30))
        assertEquals(0, computeInitialSelectorScrollIndex(targetIndex = 5, itemCount = 0))
    }

    @Test
    fun `computeSelectorScrollTarget centers target line and handles boundaries safely`() {
        // Middle line in 400px viewport with 60px row -> centered at -170px
        assertEquals(
            LyricsShareScrollTarget(index = 12, scrollOffsetPx = -170),
            computeSelectorScrollTarget(
                targetIndex = 12,
                itemCount = 40,
                viewportHeightPx = 400,
                estimatedItemHeightPx = 60,
            ),
        )

        // First line stays anchored at top
        assertEquals(
            LyricsShareScrollTarget(index = 0, scrollOffsetPx = 0),
            computeSelectorScrollTarget(
                targetIndex = 0,
                itemCount = 40,
                viewportHeightPx = 400,
                estimatedItemHeightPx = 60,
            ),
        )

        // Last line and out-of-bounds clamp to lastIndex
        assertEquals(
            LyricsShareScrollTarget(index = 39, scrollOffsetPx = -170),
            computeSelectorScrollTarget(
                targetIndex = 39,
                itemCount = 40,
                viewportHeightPx = 400,
                estimatedItemHeightPx = 60,
            ),
        )
        assertEquals(
            LyricsShareScrollTarget(index = 39, scrollOffsetPx = -170),
            computeSelectorScrollTarget(
                targetIndex = 80,
                itemCount = 40,
                viewportHeightPx = 400,
                estimatedItemHeightPx = 60,
            ),
        )

        // Empty list returns (0, 0)
        assertEquals(
            LyricsShareScrollTarget(index = 0, scrollOffsetPx = 0),
            computeSelectorScrollTarget(
                targetIndex = 3,
                itemCount = 0,
                viewportHeightPx = 400,
                estimatedItemHeightPx = 60,
            ),
        )

        // Unmeasured viewport falls back to context-above index with 0 offset
        assertEquals(
            LyricsShareScrollTarget(index = 9, scrollOffsetPx = 0),
            computeSelectorScrollTarget(
                targetIndex = 10,
                itemCount = 20,
                viewportHeightPx = 0,
                estimatedItemHeightPx = 0,
            ),
        )

        // Item taller than viewport aligns its top with viewport top (offset 0)
        assertEquals(
            LyricsShareScrollTarget(index = 5, scrollOffsetPx = 0),
            computeSelectorScrollTarget(
                targetIndex = 5,
                itemCount = 20,
                viewportHeightPx = 200,
                estimatedItemHeightPx = 320,
            ),
        )
    }
}
