package com.amplayer.navidrome.core.model

import java.time.Instant
import java.time.ZoneId

object DailyRecommendationRollover {
    const val ROLLOVER_HOUR: Int = 4

    /**
     * Returns the logical recommendation epoch day for [nowMs] in [zoneId], rolling over at
     * local wall-clock 04:00 (DST-safe: timestamps from 00:00 through 03:59 belong to the
     * previous calendar day).
     */
    fun epochDay(nowMs: Long, zoneId: ZoneId): Long {
        val zoned = Instant.ofEpochMilli(nowMs).atZone(zoneId)
        val logicalDate = if (zoned.hour < ROLLOVER_HOUR) zoned.toLocalDate().minusDays(1) else zoned.toLocalDate()
        return logicalDate.toEpochDay()
    }

    /**
     * Returns the epoch millisecond of the next local wall-clock 04:00 rollover strictly after
     * [nowMs] in [zoneId].
     */
    fun nextRolloverEpochMs(nowMs: Long, zoneId: ZoneId): Long {
        val zoned = Instant.ofEpochMilli(nowMs).atZone(zoneId)
        val nextDate = if (zoned.hour < ROLLOVER_HOUR) zoned.toLocalDate() else zoned.toLocalDate().plusDays(1)
        return nextDate.atTime(ROLLOVER_HOUR, 0).atZone(zoneId).toInstant().toEpochMilli()
    }
}
