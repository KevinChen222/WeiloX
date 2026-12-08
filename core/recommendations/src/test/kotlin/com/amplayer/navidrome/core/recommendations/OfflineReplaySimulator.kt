package com.amplayer.navidrome.core.recommendations

import java.time.LocalDate
import java.util.Locale

/**
 * Multi-day replay of one snapshot: each simulated day publishes a slate, records it as exposure
 * history for later days and advances the production sampling cursor. No new listening is
 * simulated, so this measures rotation, repetition and content mix under a frozen profile.
 */
internal object OfflineReplaySimulator {
    private const val DAY_MS = 86_400_000L
    private const val PLAYLIST_REPEAT_WINDOW_DAYS = 30

    data class DayResult(val dayIndex: Int, val report: OfflineEvaluationReport)

    fun replay(
        prepared: PreparedSnapshot,
        days: Int,
        baseOptions: OfflineEvaluationOptions,
    ): List<DayResult> {
        val snapshot = prepared.snapshot
        val baseNow = baseOptions.nowMsOverride ?: snapshot.exportedAtEpochMs
        val exposedOnDay = HashMap<String, Int>()
        var cursor: String? = baseOptions.cursorOverride ?: snapshot.samplingCursor
        val results = mutableListOf<DayResult>()
        for (dayIndex in 0 until days) {
            val exposure = HashMap<String, Int>()
            snapshot.recentExposureDaysAgo.forEach { (id, ago) -> exposure[id] = ago + dayIndex }
            exposedOnDay.forEach { (id, day) -> exposure[id] = dayIndex - day }
            val report = OfflineRecommendationEvaluator.evaluate(
                prepared,
                baseOptions.copy(
                    nowMsOverride = baseNow + dayIndex * DAY_MS,
                    dayOverride = baseOptions.dayOverride?.plus(dayIndex),
                    exposureOverride = exposure.filterValues { it in 1..45 },
                    cursorOverride = cursor.orEmpty(),
                ),
            )
            report.ranking.items.forEach { exposedOnDay[it.song.id] = dayIndex }
            cursor = report.nextCursor ?: cursor
            results += DayResult(dayIndex, report)
        }
        return results
    }

    fun format(results: List<DayResult>, playlistSongIds: Set<String>): String = buildString {
        if (results.isEmpty()) return@buildString
        appendLine("========================================================================")
        appendLine(" Multi-day Replay (${results.size} days, mode=${results.first().report.mode})")
        appendLine("========================================================================")
        appendLine(
            String.format(
                Locale.ROOT,
                "%-10s | %-12s | %-4s | %-5s | %-5s | %-5s | %-5s | %-4s | %s",
                "Day", "F/A/E", "Art", "Unlab", "Class", "OST", "Varnt", "Rpt", "Explore slots (first 6)",
            ),
        )
        val seen = HashMap<String, Int>()
        val lastSeenDay = HashMap<String, Int>()
        var playlistRepeats = 0
        var dislikedHits = 0
        val artistTotals = HashMap<String, Int>()
        for ((dayIndex, report) in results) {
            val items = report.ranking.items
            var repeats = 0
            for (item in items) {
                val id = item.song.id
                if (id in seen) repeats++
                val last = lastSeenDay[id]
                if (id in playlistSongIds && last != null && dayIndex - last <= PLAYLIST_REPEAT_WINDOW_DAYS) playlistRepeats++
                seen[id] = (seen[id] ?: 0) + 1
                lastSeenDay[id] = dayIndex
                val artist = item.song.displayArtist.ifBlank { "-" }
                artistTotals[artist] = (artistTotals[artist] ?: 0) + 1
            }
            dislikedHits += report.diversity.dislikedHitCount
            val lanes = report.diversity.laneCounts
            val d = report.diversity
            val explore = items.filter { it.lane == "EXPLORE" }.take(6).joinToString(" · ") { item ->
                "${truncate(item.song.title, 18)}/${truncate(item.song.displayArtist, 12)}"
            }
            appendLine(
                String.format(
                    Locale.ROOT,
                    "%-10s | %2d/%2d/%2d     | %4d | %5d | %5d | %5d | %5d | %4d | %s",
                    LocalDate.ofEpochDay(report.evaluatedDay),
                    lanes["FAMILIAR"] ?: 0, lanes["ADJACENT"] ?: 0, lanes["EXPLORE"] ?: 0,
                    d.uniqueArtists, d.unlabeledCount, d.classicalCount, d.soundtrackCount, d.versionVariantCount,
                    repeats, explore,
                ),
            )
        }
        val totalSlots = results.sumOf { it.report.ranking.items.size }
        appendLine()
        for (window in listOf(7, 14, 30).filter { it <= results.size }) {
            val slice = results.take(window).flatMap { it.report.ranking.items }
            val counts = slice.groupingBy { it.song.id }.eachCount()
            val artistCounts = slice.groupingBy { it.song.displayArtist }.eachCount()
            val topArtist = artistCounts.maxByOrNull { it.value }
            appendLine(
                String.format(
                    Locale.ROOT,
                    "%2d-day window: slots=%d, uniqueSongs=%d (%.1f%%), repeatedSongs=%d, maxPerSong=%d, uniqueArtists=%d, topArtist=%s ×%d (%.1f%%)",
                    window, slice.size, counts.size, counts.size * 100.0 / slice.size.coerceAtLeast(1),
                    counts.count { it.value > 1 }, counts.values.maxOrNull() ?: 0, artistCounts.size,
                    topArtist?.key ?: "-", topArtist?.value ?: 0, (topArtist?.value ?: 0) * 100.0 / slice.size.coerceAtLeast(1),
                ),
            )
        }
        appendLine("Totals        : slots=$totalSlots, playlistRepeatsWithin30d=$playlistRepeats, dislikedHits=$dislikedHits")
        appendLine(
            "Top artists   : " + artistTotals.entries.sortedByDescending { it.value }.take(12)
                .joinToString(", ") { "${it.key}=${it.value}" },
        )
        for (lane in listOf("EXPLORE", "ADJACENT", "FAMILIAR")) {
            val genres = results.flatMap { it.report.ranking.items }
                .filter { it.lane == lane }
                .map { it.song.genres.firstOrNull()?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty) ?: "(none)" }
                .groupingBy { it }.eachCount()
                .entries.sortedByDescending { it.value }.take(10)
            appendLine(String.format(Locale.ROOT, "%-14s: ", "$lane genres") + genres.joinToString(", ") { "${it.key}=${it.value}" })
            val languages = results.flatMap { it.report.ranking.items }
                .filter { it.lane == lane }
                .map { RecommendationTrackTraits.languageKey(it.song) ?: "?" }
                .groupingBy { it }.eachCount()
                .entries.sortedByDescending { it.value }
            appendLine(String.format(Locale.ROOT, "%-14s: ", "$lane lang") + languages.joinToString(", ") { "${it.key}=${it.value}" })
        }
        appendLine("========================================================================")
    }

    private fun truncate(text: String, maxLen: Int): String =
        if (text.length <= maxLen) text else text.take(maxLen - 1) + "…"
}
