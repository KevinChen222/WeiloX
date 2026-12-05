package com.amplayer.navidrome.core.playback.lyrics

import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LockscreenLyricsTimelineTest {

    private val serverId = ServerId("srv-1")

    private fun syncedTrack(
        lines: List<LyricLine>,
        offsetMs: Long = 0L,
        isSynced: Boolean = true,
    ): LyricsTrack = LyricsTrack(
        songId = "song-1",
        serverId = serverId,
        lines = persistentListOf<LyricLine>().addAll(lines),
        source = LyricsSource.LRCLIB,
        offsetMs = offsetMs,
        isSynced = isSynced,
    )

    @Test
    fun unsyncedAndInterludeOnlyTracks_returnEmptyNullFrame() {
        val unsynced = syncedTrack(
            lines = listOf(LyricLine(startTimeMs = 0L, text = "Plain text")),
            isSynced = false,
        )
        assertEquals(LockscreenLyricFrame(null, null), resolveLockscreenLyricFrame(unsynced, 5_000L, 1f))

        val interludeOnly = syncedTrack(
            lines = listOf(
                LyricLine(startTimeMs = 1_000L, endTimeMs = 4_000L, text = ""),
                LyricLine(startTimeMs = 5_000L, text = "   "),
            ),
        )
        assertEquals(LockscreenLyricFrame(null, null), resolveLockscreenLyricFrame(interludeOnly, 2_000L, 1f))
    }

    @Test
    fun beforeFirstLine_returnsNullDisplayAndSchedulesFirstLineStart() {
        val track = syncedTrack(
            lines = listOf(
                LyricLine(startTimeMs = 10_000L, text = "First line"),
                LyricLine(startTimeMs = 15_000L, text = "Second line"),
            ),
        )
        val frame = resolveLockscreenLyricFrame(track, positionMs = 3_000L, playbackSpeed = 1f)
        assertNull(frame.displayText)
        assertEquals(7_000L, frame.nextTransitionDelayMs)
    }

    @Test
    fun activeLineAndEndTimeGap_transitionsCleanlyAndClearsDuringInterludeGap() {
        val track = syncedTrack(
            lines = listOf(
                LyricLine(startTimeMs = 10_000L, endTimeMs = 13_000L, text = "  Line\nOne  "),
                LyricLine(startTimeMs = 14_000L, endTimeMs = 18_000L, text = ""),
                LyricLine(startTimeMs = 20_000L, endTimeMs = 24_000L, text = "Line Two"),
            ),
        )

        // Inside Line One -> next boundary is Line One's endTimeMs (13_000), not Line Two (20_000).
        val active1 = resolveLockscreenLyricFrame(track, positionMs = 11_000L, playbackSpeed = 1f)
        assertEquals("Line One", active1.displayText)
        assertEquals(2_000L, active1.nextTransitionDelayMs)

        // In gap after Line One ended -> displayText=null, schedules Line Two start (20_000).
        val gap = resolveLockscreenLyricFrame(track, positionMs = 15_000L, playbackSpeed = 1f)
        assertNull(gap.displayText)
        assertEquals(5_000L, gap.nextTransitionDelayMs)

        // Inside last line (with endTimeMs) -> schedules its endTimeMs.
        val active2 = resolveLockscreenLyricFrame(track, positionMs = 21_500L, playbackSpeed = 1f)
        assertEquals("Line Two", active2.displayText)
        assertEquals(2_500L, active2.nextTransitionDelayMs)

        // After last line's endTimeMs -> cleared with no further transitions.
        val afterEnd = resolveLockscreenLyricFrame(track, positionMs = 24_000L, playbackSpeed = 1f)
        assertEquals(LockscreenLyricFrame(null, null), afterEnd)
    }

    @Test
    fun trackOffsetPositiveAndNegative_matchesEffectivePositionSemantics() {
        val lines = listOf(
            LyricLine(startTimeMs = 10_000L, text = "Chorus"),
            LyricLine(startTimeMs = 15_000L, text = "Next"),
        )

        // Positive offset (+500ms): lyrics activate 500ms earlier in media time (at pos=9_500ms).
        val positive = syncedTrack(lines, offsetMs = 500L)
        val at9500 = resolveLockscreenLyricFrame(positive, positionMs = 9_500L, playbackSpeed = 1f)
        assertEquals("Chorus", at9500.displayText)
        assertEquals(5_000L, at9500.nextTransitionDelayMs)

        // Negative offset (-1_000ms): lyrics activate 1s later (at pos=10_000ms, effectivePos=9_000ms -> 1s wait).
        val negative = syncedTrack(lines, offsetMs = -1_000L)
        val at10000 = resolveLockscreenLyricFrame(negative, positionMs = 10_000L, playbackSpeed = 1f)
        assertNull(at10000.displayText)
        assertEquals(1_000L, at10000.nextTransitionDelayMs)
    }

    @Test
    fun playbackSpeedScalingAndMinDelayFloor_behaveAccurately() {
        val track = syncedTrack(
            lines = listOf(
                LyricLine(startTimeMs = 10_000L, text = "Line A"),
                LyricLine(startTimeMs = 14_000L, text = "Line B"),
            ),
        )

        // 2.0x speed halves wall-clock delay (4000ms / 2.0 = 2000ms).
        val fast = resolveLockscreenLyricFrame(track, positionMs = 10_000L, playbackSpeed = 2.0f)
        assertEquals("Line A", fast.displayText)
        assertEquals(2_000L, fast.nextTransitionDelayMs)

        // 0.5x speed doubles wall-clock delay (4000ms / 0.5 = 8000ms).
        val slow = resolveLockscreenLyricFrame(track, positionMs = 10_000L, playbackSpeed = 0.5f)
        assertEquals("Line A", slow.displayText)
        assertEquals(8_000L, slow.nextTransitionDelayMs)

        // Tiny remaining delta is clamped to minDelayMs floor (200ms).
        val nearBoundary = resolveLockscreenLyricFrame(track, positionMs = 13_950L, playbackSpeed = 1.0f, minDelayMs = 200L)
        assertEquals("Line A", nearBoundary.displayText)
        assertEquals(200L, nearBoundary.nextTransitionDelayMs)
    }
}
