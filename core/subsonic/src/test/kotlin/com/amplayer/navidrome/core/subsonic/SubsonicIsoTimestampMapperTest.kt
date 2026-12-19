package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubsonicIsoTimestampMapperTest {

    private fun referenceParseIsoTimestampMs(raw: String?): Long? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { Instant.parse(trimmed).toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(trimmed).toInstant().toEpochMilli() }
            .recoverCatching { LocalDateTime.parse(trimmed).toInstant(ZoneOffset.UTC).toEpochMilli() }
            .getOrNull()
    }

    @Test
    fun `parseIsoTimestampMs matches reference parser across UTC, offsets, local timestamps, and invalid inputs`() {
        val samples = listOf(
            null,
            "",
            "   ",
            "2025-05-01T12:34:56Z",
            "2025-05-01T12:34:56.789Z",
            "2025-05-01T12:34:56.123456789Z",
            "  2025-05-01t12:34:56z  ",
            "2025-05-01T20:34:56+08:00",
            "2025-05-01T07:04:56.250-05:30",
            "2025-05-01T12:34:56+00:00",
            "2025-05-01t12:34:56-04:00",
            "2025-05-01T12:34:56",
            "2025-05-01T12:34:56.45",
            "2025-05-01t00:00:00",
            "+10000-01-01T00:00:00Z",
            "-0001-12-31T23:59:59Z",
            "+999999999-12-31T23:59:59Z",
            "2025-05-01",
            "2025-05-01 12:34:56",
            "2025-13-01T00:00:00Z",
            "2025-05-01T25:00:00+08:00",
            "2025-05-01T99:99:99",
            "not-a-timestamp",
            "Z",
            "T+",
        )

        for (sample in samples) {
            assertEquals(
                "Mismatch for input <$sample>",
                referenceParseIsoTimestampMs(sample),
                SubsonicMappers.parseIsoTimestampMs(sample),
            )
        }

        assertEquals(1_746_102_896_000L, SubsonicMappers.parseIsoTimestampMs("2025-05-01T12:34:56Z"))
        assertEquals(1_746_102_896_000L, SubsonicMappers.parseIsoTimestampMs("2025-05-01T20:34:56+08:00"))
        assertEquals(1_746_102_896_000L, SubsonicMappers.parseIsoTimestampMs("2025-05-01T12:34:56"))
        assertNull(SubsonicMappers.parseIsoTimestampMs("invalid"))
    }
}
