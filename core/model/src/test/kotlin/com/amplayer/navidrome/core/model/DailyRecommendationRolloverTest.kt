package com.amplayer.navidrome.core.model

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyRecommendationRolloverTest {

    @Test
    fun epochDayRollsOverAtLocal0400Boundary() {
        val shanghai = ZoneId.of("Asia/Shanghai")
        val dayBefore = LocalDate.of(2026, 12, 8).toEpochDay()
        val currentDay = LocalDate.of(2026, 12, 9).toEpochDay()

        val atMidnight = ZonedDateTime.of(2026, 12, 9, 0, 0, 0, 0, shanghai).toInstant().toEpochMilli()
        val justBeforeRollover = ZonedDateTime.of(2026, 12, 9, 3, 59, 59, 999_000_000, shanghai).toInstant().toEpochMilli()
        val atRollover = ZonedDateTime.of(2026, 12, 9, 4, 0, 0, 0, shanghai).toInstant().toEpochMilli()
        val lateNight = ZonedDateTime.of(2026, 12, 9, 23, 59, 59, 999_000_000, shanghai).toInstant().toEpochMilli()

        assertEquals(4, DailyRecommendationRollover.ROLLOVER_HOUR)
        assertEquals(dayBefore, DailyRecommendationRollover.epochDay(atMidnight, shanghai))
        assertEquals(dayBefore, DailyRecommendationRollover.epochDay(justBeforeRollover, shanghai))
        assertEquals(currentDay, DailyRecommendationRollover.epochDay(atRollover, shanghai))
        assertEquals(currentDay, DailyRecommendationRollover.epochDay(lateNight, shanghai))
    }

    @Test
    fun nextRolloverEpochMsStrictlyFollowsNowBeforeAtAndAfter0400() {
        val utc = ZoneOffset.UTC
        val sameDay0400 = ZonedDateTime.of(2026, 12, 9, 4, 0, 0, 0, utc).toInstant().toEpochMilli()
        val nextDay0400 = ZonedDateTime.of(2026, 12, 10, 4, 0, 0, 0, utc).toInstant().toEpochMilli()

        val before = ZonedDateTime.of(2026, 12, 9, 3, 59, 59, 999_000_000, utc).toInstant().toEpochMilli()
        val atExact = sameDay0400
        val after = ZonedDateTime.of(2026, 12, 9, 4, 0, 0, 1_000_000, utc).toInstant().toEpochMilli()

        assertEquals(sameDay0400, DailyRecommendationRollover.nextRolloverEpochMs(before, utc))
        assertEquals(nextDay0400, DailyRecommendationRollover.nextRolloverEpochMs(atExact, utc))
        assertEquals(nextDay0400, DailyRecommendationRollover.nextRolloverEpochMs(after, utc))
        assertTrue(DailyRecommendationRollover.nextRolloverEpochMs(atExact, utc) > atExact)
    }

    @Test
    fun dstSpringForwardPreservesWallClock0400Rollover() {
        // America/New_York springs forward on 2025-03-09: 02:00 EST -> 03:00 EDT.
        val ny = ZoneId.of("America/New_York")
        val mar8 = LocalDate.of(2025, 3, 8).toEpochDay()
        val mar9 = LocalDate.of(2025, 3, 9).toEpochDay()

        val beforeJump = ZonedDateTime.of(2025, 3, 9, 1, 30, 0, 0, ny).toInstant().toEpochMilli()
        val justBeforeRollover = ZonedDateTime.of(2025, 3, 9, 3, 59, 59, 999_000_000, ny).toInstant().toEpochMilli()
        val atRollover = ZonedDateTime.of(2025, 3, 9, 4, 0, 0, 0, ny).toInstant().toEpochMilli()

        assertEquals(mar8, DailyRecommendationRollover.epochDay(beforeJump, ny))
        assertEquals(mar8, DailyRecommendationRollover.epochDay(justBeforeRollover, ny))
        assertEquals(mar9, DailyRecommendationRollover.epochDay(atRollover, ny))

        // 01:30 EST -> 04:00 EDT is 1.5 wall-elapsed hours (02:00-03:00 skipped).
        val nextFromBeforeJump = DailyRecommendationRollover.nextRolloverEpochMs(beforeJump, ny)
        assertEquals(atRollover, nextFromBeforeJump)
        assertEquals(90L * 60_000L, nextFromBeforeJump - beforeJump)
    }

    @Test
    fun dstFallBackPreservesWallClock0400Rollover() {
        // America/New_York falls back on 2025-11-02: 01:00-01:59 occurs twice (EDT then EST).
        val ny = ZoneId.of("America/New_York")
        val nov1 = LocalDate.of(2025, 11, 1).toEpochDay()
        val nov2 = LocalDate.of(2025, 11, 2).toEpochDay()

        val first0130 = LocalDateTime.of(2025, 11, 2, 1, 30)
            .atZone(ny).withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
        val second0130 = LocalDateTime.of(2025, 11, 2, 1, 30)
            .atZone(ny).withLaterOffsetAtOverlap().toInstant().toEpochMilli()
        val justBeforeRollover = ZonedDateTime.of(2025, 11, 2, 3, 59, 59, 999_000_000, ny).toInstant().toEpochMilli()
        val atRollover = ZonedDateTime.of(2025, 11, 2, 4, 0, 0, 0, ny).toInstant().toEpochMilli()

        assertEquals(nov1, DailyRecommendationRollover.epochDay(first0130, ny))
        assertEquals(nov1, DailyRecommendationRollover.epochDay(second0130, ny))
        assertEquals(nov1, DailyRecommendationRollover.epochDay(justBeforeRollover, ny))
        assertEquals(nov2, DailyRecommendationRollover.epochDay(atRollover, ny))

        // First 01:30 EDT -> 04:00 EST is 3.5 elapsed hours; second 01:30 EST -> 04:00 EST is 2.5 elapsed hours.
        assertEquals(atRollover, DailyRecommendationRollover.nextRolloverEpochMs(first0130, ny))
        assertEquals(210L * 60_000L, DailyRecommendationRollover.nextRolloverEpochMs(first0130, ny) - first0130)
        assertEquals(atRollover, DailyRecommendationRollover.nextRolloverEpochMs(second0130, ny))
        assertEquals(150L * 60_000L, DailyRecommendationRollover.nextRolloverEpochMs(second0130, ny) - second0130)
    }
}
