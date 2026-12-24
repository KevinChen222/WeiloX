package com.amplayer.navidrome.core.model

import java.util.Locale

/**
 * Granularity of a parsed release date without fabricating omitted month or day components.
 */
enum class ReleaseDatePrecision {
    YEAR,
    YEAR_MONTH,
    YEAR_MONTH_DAY,
}

/**
 * Normalized calendar release date preserving exact source precision (`YYYY`, `YYYY-MM`, or
 * `YYYY-MM-DD`).
 */
data class NormalizedReleaseDate(
    val year: Int,
    val month: Int? = null,
    val day: Int? = null,
) {
    init {
        require(year in 1..9999) { "Release year must be in 1..9999, was $year" }
        require(month == null || month in 1..12) { "Release month must be null or in 1..12, was $month" }
        require(day == null || (month != null && day in 1..ReleaseDateUtils.daysInMonth(year, month))) {
            "Release day $day is invalid for $year-$month"
        }
    }

    val precision: ReleaseDatePrecision
        get() = when {
            month != null && day != null -> ReleaseDatePrecision.YEAR_MONTH_DAY
            month != null -> ReleaseDatePrecision.YEAR_MONTH
            else -> ReleaseDatePrecision.YEAR
        }

    fun toIsoString(): String = when {
        month != null && day != null -> String.format(Locale.ROOT, "%04d-%02d-%02d", year, month, day)
        month != null -> String.format(Locale.ROOT, "%04d-%02d", year, month)
        else -> String.format(Locale.ROOT, "%04d", year)
    }
}

/**
 * Pure JVM utilities for precision-preserving release date parsing, formatting, comparison, and
 * conservative "Latest Release" selection across Local, OpenSubsonic, and Plugin sources.
 */
object ReleaseDateUtils {

    private val DATE_PARTS_REGEX = Regex("""^(\d{4})(?:[-/.](\d{1,2})(?:[-/.](\d{1,2}))?)?$""")

    fun daysInMonth(year: Int, month: Int): Int = when (month) {
        1, 3, 5, 7, 8, 10, 12 -> 31
        4, 6, 9, 11 -> 30
        2 -> if ((year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)) 29 else 28
        else -> 0
    }

    /**
     * Constructs a [NormalizedReleaseDate] from integer date components without fabricating
     * missing month or day values. Non-positive values are treated as unspecified.
     */
    fun fromParts(year: Int?, month: Int? = null, day: Int? = null): NormalizedReleaseDate? {
        val safeYear = year?.takeIf { it in 1..9999 } ?: return null
        val safeMonth = month?.takeIf { it in 1..12 }
        val safeDay = if (safeMonth != null) {
            day?.takeIf { it in 1..daysInMonth(safeYear, safeMonth) }
        } else {
            null
        }
        return NormalizedReleaseDate(year = safeYear, month = safeMonth, day = safeDay)
    }

    /**
     * Parses ISO-like date strings (`YYYY`, `YYYY-MM`, `YYYY-MM-DD`, slash/dot variants, or
     * ISO-8601 timestamp prefixes) without fabricating omitted month or day components.
     */
    fun parse(raw: String?): NormalizedReleaseDate? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val dateToken = trimmed
            .substringBefore('T')
            .substringBefore('t')
            .substringBefore(' ')
            .trim()
        val match = DATE_PARTS_REGEX.matchEntire(dateToken) ?: return null
        val year = match.groupValues[1].toIntOrNull()?.takeIf { it in 1..9999 } ?: return null
        val monthStr = match.groupValues[2]
        val dayStr = match.groupValues[3]
        if (monthStr.isEmpty()) {
            return NormalizedReleaseDate(year = year)
        }
        val rawMonth = monthStr.toIntOrNull() ?: return null
        if (rawMonth == 0) {
            return NormalizedReleaseDate(year = year)
        }
        if (rawMonth !in 1..12) return null
        if (dayStr.isEmpty()) {
            return NormalizedReleaseDate(year = year, month = rawMonth)
        }
        val rawDay = dayStr.toIntOrNull() ?: return null
        if (rawDay == 0) {
            return NormalizedReleaseDate(year = year, month = rawMonth)
        }
        if (rawDay !in 1..daysInMonth(year, rawMonth)) return null
        return NormalizedReleaseDate(year = year, month = rawMonth, day = rawDay)
    }

    fun normalize(raw: String?, fallbackYear: Int? = null): String? =
        parse(raw)?.toIsoString() ?: fromParts(fallbackYear)?.toIsoString()

    fun extractYear(raw: String?, fallbackYear: Int? = null): Int? =
        parse(raw)?.year ?: fallbackYear?.takeIf { it in 1..9999 }

    /**
     * Formats a display label preserving exact precision (`YYYY-MM-DD`, `YYYY-MM`, or `YYYY`).
     */
    fun formatDisplayLabel(originalReleaseDate: String?, fallbackYear: Int? = null): String? =
        normalize(originalReleaseDate, fallbackYear)

    fun resolveAlbumDate(album: Album): NormalizedReleaseDate? =
        parse(album.originalReleaseDate) ?: fromParts(album.year)

    fun resolveSongDate(song: Song): NormalizedReleaseDate? =
        parse(song.originalReleaseDate) ?: fromParts(song.year)

    /**
     * Strict weak-ordering comparator sorting newest dates first and missing (`null`) dates last.
     * Within the same year/month, more specific dates precede unspecified dates deterministically.
     */
    fun compareReleaseDatesDesc(a: NormalizedReleaseDate?, b: NormalizedReleaseDate?): Int {
        if (a == null && b == null) return 0
        if (a == null) return 1
        if (b == null) return -1
        val yearCmp = b.year.compareTo(a.year)
        if (yearCmp != 0) return yearCmp
        val monthCmp = (b.month ?: 0).compareTo(a.month ?: 0)
        if (monthCmp != 0) return monthCmp
        return (b.day ?: 0).compareTo(a.day ?: 0)
    }

    /**
     * Strict weak-ordering comparator sorting oldest dates first and missing (`null`) dates last.
     */
    fun compareReleaseDatesAsc(a: NormalizedReleaseDate?, b: NormalizedReleaseDate?): Int {
        if (a == null && b == null) return 0
        if (a == null) return 1
        if (b == null) return -1
        val yearCmp = a.year.compareTo(b.year)
        if (yearCmp != 0) return yearCmp
        val monthCmp = (a.month ?: Int.MAX_VALUE).compareTo(b.month ?: Int.MAX_VALUE)
        if (monthCmp != 0) return monthCmp
        return (a.day ?: Int.MAX_VALUE).compareTo(b.day ?: Int.MAX_VALUE)
    }

    fun compareAlbumsReleaseDateDesc(a: Album, b: Album): Int =
        compareReleaseDatesDesc(resolveAlbumDate(a), resolveAlbumDate(b))

    fun compareAlbumsReleaseDateAsc(a: Album, b: Album): Int =
        compareReleaseDatesAsc(resolveAlbumDate(a), resolveAlbumDate(b))

    /**
     * Selects a "Latest Release" card target conservatively:
     * 1. Returns [explicitLatest] whenever explicitly supplied by the source.
     * 2. Returns `null` when [hasMoreAlbums] is true (pagination incomplete) so unpaged releases
     *    cannot be mislabeled.
     * 3. Returns the unique album with the highest reliable release date, or `null` whenever a
     *    same-year year-only tie, same-month month-only tie, or exact date tie makes "latest"
     *    ambiguous.
     */
    fun selectSafeLatestRelease(
        albums: List<Album>,
        explicitLatest: Album? = null,
        hasMoreAlbums: Boolean = false,
    ): Album? {
        if (explicitLatest != null) return explicitLatest
        if (hasMoreAlbums || albums.isEmpty()) return null

        val dated = albums
            .distinctBy { it.id }
            .mapNotNull { album -> resolveAlbumDate(album)?.let { date -> album to date } }
        if (dated.isEmpty()) return null

        val maxYear = dated.maxOf { it.second.year }
        val inMaxYear = dated.filter { it.second.year == maxYear }
        if (inMaxYear.size == 1) return inMaxYear[0].first
        if (inMaxYear.any { it.second.month == null }) return null

        val maxMonth = inMaxYear.maxOf { it.second.month!! }
        val inMaxMonth = inMaxYear.filter { it.second.month == maxMonth }
        if (inMaxMonth.size == 1) return inMaxMonth[0].first
        if (inMaxMonth.any { it.second.day == null }) return null

        val maxDay = inMaxMonth.maxOf { it.second.day!! }
        val inMaxDay = inMaxMonth.filter { it.second.day == maxDay }
        return if (inMaxDay.size == 1) inMaxDay[0].first else null
    }
}
