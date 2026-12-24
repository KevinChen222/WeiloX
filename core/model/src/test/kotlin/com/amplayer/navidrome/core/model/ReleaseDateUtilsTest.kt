package com.amplayer.navidrome.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseDateUtilsTest {

    private val serverId = ServerId("srv-1")

    private fun album(
        id: String,
        title: String = "Album $id",
        year: Int? = null,
        originalReleaseDate: String? = null,
    ) = Album(
        id = id,
        serverId = serverId,
        title = title,
        displayArtist = "Artist",
        year = year,
        originalReleaseDate = originalReleaseDate,
    )

    @Test
    fun `parses and formats ISO dates without fabricating month or day`() {
        val full = requireNotNull(ReleaseDateUtils.parse("2026-03-15"))
        assertEquals(ReleaseDatePrecision.YEAR_MONTH_DAY, full.precision)
        assertEquals("2026-03-15", full.toIsoString())

        val yearMonth = requireNotNull(ReleaseDateUtils.parse("2026-3"))
        assertEquals(ReleaseDatePrecision.YEAR_MONTH, yearMonth.precision)
        assertEquals("2026-03", yearMonth.toIsoString())
        assertNull(yearMonth.day)

        val yearOnly = requireNotNull(ReleaseDateUtils.parse("2026"))
        assertEquals(ReleaseDatePrecision.YEAR, yearOnly.precision)
        assertEquals("2026", yearOnly.toIsoString())
        assertNull(yearOnly.month)
        assertNull(yearOnly.day)

        // Zero month/day from taggers degrades cleanly without inventing -01.
        assertEquals("2026", ReleaseDateUtils.parse("2026-00-00")?.toIsoString())
        assertEquals("2026-05", ReleaseDateUtils.parse("2026-05-00")?.toIsoString())

        // Slash/dot and ISO timestamp prefix supported; leap-year validated.
        assertEquals("2024-02-29", ReleaseDateUtils.parse("2024/02/29")?.toIsoString())
        assertEquals("2026-03-15", ReleaseDateUtils.parse("2026-03-15T08:00:00Z")?.toIsoString())
        assertNull(ReleaseDateUtils.parse("2025-02-29"))
        assertNull(ReleaseDateUtils.parse("2026-13-01"))
        assertNull(ReleaseDateUtils.parse("not-a-date"))

        // Display label preserves exact precision.
        assertEquals("2026-03-15", ReleaseDateUtils.formatDisplayLabel("2026-03-15", 2026))
        assertEquals("2026-03", ReleaseDateUtils.formatDisplayLabel("2026-03", 2026))
        assertEquals("2026", ReleaseDateUtils.formatDisplayLabel(null, 2026))
        assertNull(ReleaseDateUtils.formatDisplayLabel(null, null))
    }

    @Test
    fun `fromParts rejects missing month when day is provided without fabricating month`() {
        val noMonth = requireNotNull(ReleaseDateUtils.fromParts(year = 2026, month = null, day = 15))
        assertEquals(ReleaseDatePrecision.YEAR, noMonth.precision)
        assertEquals("2026", noMonth.toIsoString())
        assertNull(ReleaseDateUtils.fromParts(year = 0, month = 3, day = 15))
    }

    @Test
    fun `AlbumSortComparators ReleaseYearDescending tie-breaks same-year albums using originalReleaseDate`() {
        val albums = listOf(
            album(id = "a-year-only", title = "AAA Year Only", year = 2026, originalReleaseDate = null),
            album(id = "a-jan", title = "ZZZ Jan", year = 2026, originalReleaseDate = "2026-01-10"),
            album(id = "a-nov", title = "MMM Nov", year = 2026, originalReleaseDate = "2026-11-02"),
            album(id = "a-nov-month", title = "BBB Nov Month", year = 2026, originalReleaseDate = "2026-11"),
            album(id = "a-2025", title = "CCC 2025", year = 2025, originalReleaseDate = "2025-12-31"),
            album(id = "a-nodate", title = "000 No Date", year = null, originalReleaseDate = null),
        )

        val sorted = AlbumSortComparators.sortByReleaseYear(albums, descending = true)
        assertEquals(
            listOf("a-nov", "a-nov-month", "a-jan", "a-year-only", "a-2025", "a-nodate"),
            sorted.map { it.id },
        )
        assertTrue(ReleaseDateUtils.compareReleaseDatesDesc(ReleaseDateUtils.parse("2026-05-01"), ReleaseDateUtils.parse("2026-03-15")) < 0)
    }

    @Test
    fun `selectSafeLatestRelease prioritizes explicitLatest and refuses ambiguous or unpaged sets`() {
        val explicit = album(id = "explicit", year = 2025, originalReleaseDate = "2025-08-01")
        val a2026May = album(id = "may", year = 2026, originalReleaseDate = "2026-05-12")
        val a2026Mar = album(id = "mar", year = 2026, originalReleaseDate = "2026-03-15")
        val a2026YearOnly = album(id = "yr", year = 2026)
        val a2026YearOnly2 = album(id = "yr2", year = 2026)
        val a2025 = album(id = "old", year = 2025)

        // 1. Explicit latest always wins even when hasMoreAlbums == true
        assertEquals(
            explicit,
            ReleaseDateUtils.selectSafeLatestRelease(
                albums = listOf(a2026May, a2026Mar),
                explicitLatest = explicit,
                hasMoreAlbums = true,
            ),
        )

        // 2. Incomplete pagination without explicit latest returns null
        assertNull(
            ReleaseDateUtils.selectSafeLatestRelease(
                albums = listOf(a2026May, a2025),
                explicitLatest = null,
                hasMoreAlbums = true,
            ),
        )

        // 3. Unambiguous single max date wins
        assertEquals(
            a2026May,
            ReleaseDateUtils.selectSafeLatestRelease(
                albums = listOf(a2026Mar, a2026May, a2025),
                hasMoreAlbums = false,
            ),
        )

        // 4. Unique max year with year-only date is unambiguous
        assertEquals(
            a2026YearOnly,
            ReleaseDateUtils.selectSafeLatestRelease(
                albums = listOf(a2026YearOnly, a2025),
                hasMoreAlbums = false,
            ),
        )

        // 5. Same-year year-only tie returns null
        assertNull(
            ReleaseDateUtils.selectSafeLatestRelease(
                albums = listOf(a2026YearOnly, a2026YearOnly2),
                hasMoreAlbums = false,
            ),
        )

        // 6. Same-year mix of full date and year-only returns null (year-only could be later)
        assertNull(
            ReleaseDateUtils.selectSafeLatestRelease(
                albums = listOf(a2026May, a2026YearOnly),
                hasMoreAlbums = false,
            ),
        )

        // 7. Exact same-day tie returns null
        val sameDayDup = album(id = "may-dup", year = 2026, originalReleaseDate = "2026-05-12")
        assertNull(
            ReleaseDateUtils.selectSafeLatestRelease(
                albums = listOf(a2026May, sameDayDup),
                hasMoreAlbums = false,
            ),
        )

        // 8. All undated returns null
        assertNull(
            ReleaseDateUtils.selectSafeLatestRelease(
                albums = listOf(album(id = "u1"), album(id = "u2")),
                hasMoreAlbums = false,
            ),
        )
    }
}
