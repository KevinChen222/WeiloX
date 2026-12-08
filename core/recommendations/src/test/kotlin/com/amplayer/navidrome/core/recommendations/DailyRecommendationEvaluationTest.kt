package com.amplayer.navidrome.core.recommendations

import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Offline multi-day replay evaluation benchmark for [DailyRecommendationRanker] and
 * [DailyRecommendationWeights].
 *
 * Quantifies core recommendation quality invariants over continuous 35-day daily refreshes:
 * - 30-day repeat rate (target: 0.0% when catalog headroom permits)
 * - Per-day artist / album / genre diversity caps and non-adjacent artist spacing
 * - Permanent DISLIKE exclusion
 * - Cold-start (zero-signal and legacy-history) vs warm-start preference hit rate
 * - Weight-tuning sensitivity and full determinism
 */
class DailyRecommendationEvaluationTest {

    private val server = ServerId("eval-server")

    @Test
    fun thirtyFiveDayReplayMaintainsZero30DayRepeatRateDiversityCapsAndPreferenceLift() {
        val catalog = buildSyntheticCatalog()
        val preferredGenres = setOf(GENRES[0], GENRES[1])
        val dislikedSongs = catalog.filter { it.artistId == artistId(11, 0) }.take(5).map(Song::id).toSet()

        val starredIds = buildSet {
            for (g in 0..1) {
                for (a in 0 until ARTISTS_PER_GENRE) {
                    add(songId(g, a, 0))
                }
            }
        }
        val songsWithStars = catalog.map { song ->
            if (song.id in starredIds) {
                song.copy(isStarred = true, starredAtEpochMs = BASE_NOW_MS - 12L * DAY_MS)
            } else {
                song
            }
        }

        val initialEvents = buildList {
            for (g in 0..1) {
                for (a in 0 until ARTISTS_PER_GENRE) {
                    add(
                        ListenSignal(
                            songId = songId(g, a, 1),
                            occurredAtMs = BASE_NOW_MS - (4L + a) * DAY_MS,
                            heardMs = 210_000L,
                            earlySkip = false,
                            outcome = ListenOutcome.COMPLETED,
                        ),
                    )
                    if (a < 5) {
                        add(
                            ListenSignal(
                                songId = songId(g, a, 2),
                                occurredAtMs = BASE_NOW_MS - (6L + a) * DAY_MS,
                                heardMs = 220_000L,
                                earlySkip = false,
                                outcome = ListenOutcome.REPLAY,
                            ),
                        )
                    }
                }
            }
            for (dislikedId in dislikedSongs) {
                add(
                    ListenSignal(
                        songId = dislikedId,
                        occurredAtMs = BASE_NOW_MS - 120L * DAY_MS,
                        heardMs = 0L,
                        earlySkip = false,
                        outcome = ListenOutcome.DISLIKE,
                    ),
                )
            }
        }

        val metrics = runReplayEvaluation(
            songs = songsWithStars,
            initialEvents = initialEvents,
            preferredGenres = preferredGenres,
            dislikedSongIds = dislikedSongs,
            days = REPLAY_DAYS,
            // Familiar songs normally rotate after a shorter cooldown; this replay checks the full
            // 30-day window across every lane.
            weights = DailyRecommendationWeights(familiarExposureCooldownDays = 30),
            simulateDailyFeedback = true,
        )

        assertEquals("Every replay day must emit a full 24-track slate", REPLAY_DAYS * SLATE_SIZE, metrics.totalSlots)
        assertEquals("30-day rolling repeat count must be zero across 35-day replay", 0, metrics.repeatsWithin30Days)
        assertEquals("30-day repeat rate must be 0.0", 0.0, metrics.repeatRate30Days, 0.0)
        assertEquals("Permanently disliked tracks must never surface", 0, metrics.dislikedHits)
        assertTrue("Max per-artist tracks per day (${metrics.maxArtistPerDay}) must be <= 2", metrics.maxArtistPerDay <= 2)
        assertTrue("Max per-album tracks per day (${metrics.maxAlbumPerDay}) must be <= 2", metrics.maxAlbumPerDay <= 2)
        assertTrue("Max per-genre tracks per day (${metrics.maxGenrePerDay}) must be <= 6", metrics.maxGenrePerDay <= 6)
        assertEquals("Adjacent same-artist tracks must be zero across all days", 0, metrics.adjacentSameArtistViolations)
        assertTrue(
            "Unique songs over 35 days (${metrics.uniqueSongsRecommended}) must cover at least 30 full non-repeating days (>= 720)",
            metrics.uniqueSongsRecommended >= 30 * SLATE_SIZE,
        )

        val catalogPreferredShare = 2.0 / GENRES.size
        assertTrue(
            "First-7-day preferred-genre hit rate (${metrics.preferredHitRateFirst7Days}) must strongly beat catalog baseline ($catalogPreferredShare)",
            metrics.preferredHitRateFirst7Days >= 0.40,
        )
        assertTrue(
            "Full 35-day preferred-genre hit rate (${metrics.preferredHitRateOverall}) must stay above catalog baseline ($catalogPreferredShare)",
            metrics.preferredHitRateOverall >= 0.22,
        )
    }

    @Test
    fun coldStartAndWarmStartPreferenceHitRatesBeatZeroSignalBaseline() {
        val catalog = buildSyntheticCatalog()
        val preferredGenres = setOf(GENRES[0], GENRES[4]) // Jazz + Ambient (2/12 = 16.7% of catalog)

        // 1. Zero-signal cold start (average over 5 days for a stable baseline)
        val zeroSignalMetrics = runReplayEvaluation(
            songs = catalog,
            initialEvents = emptyList(),
            preferredGenres = preferredGenres,
            dislikedSongIds = emptySet(),
            days = 5,
            weights = DailyRecommendationWeights(),
            simulateDailyFeedback = false,
        )
        assertEquals(5 * SLATE_SIZE, zeroSignalMetrics.totalSlots)
        assertEquals(0, zeroSignalMetrics.repeatsWithin30Days)
        assertTrue(zeroSignalMetrics.maxArtistPerDay <= 3)
        assertTrue(zeroSignalMetrics.maxAlbumPerDay <= 2)
        assertTrue(zeroSignalMetrics.maxGenrePerDay <= 6)
        assertEquals(0, zeroSignalMetrics.adjacentSameArtistViolations)

        // 2. Legacy-history cold start (< 10 local events, seeded from legacy history + a few stars)
        val legacyTimestamps = buildMap {
            for (g in listOf(0, 4)) {
                for (a in 0 until ARTISTS_PER_GENRE) {
                    put(songId(g, a, 1), BASE_NOW_MS - (10L + a) * DAY_MS)
                }
            }
        }
        val legacyStarredIds = setOf(
            songId(0, 0, 0), songId(0, 1, 0), songId(0, 2, 0),
            songId(4, 0, 0), songId(4, 1, 0), songId(4, 2, 0),
        )
        val legacyCatalog = catalog.map { song ->
            if (song.id in legacyStarredIds) song.copy(isStarred = true, starredAtEpochMs = BASE_NOW_MS - 5L * DAY_MS) else song
        }
        val legacyResult = DailyRecommendationRanker.rankWithAffinity(
            RankInput(
                serverId = server,
                folderKey = "all",
                day = BASE_DAY,
                nowMs = BASE_NOW_MS,
                manualOrdinal = 0,
                songs = legacyCatalog,
                events = emptyList(),
                legacyHistoryTimestamps = legacyTimestamps,
            ),
        )
        val legacyHitRate = legacyResult.songs.count { it.primaryGenre in preferredGenres }.toDouble() / legacyResult.songs.size
        assertEquals(SLATE_SIZE, legacyResult.songs.size)
        assertTrue(
            "Legacy cold-start preferred hit rate ($legacyHitRate) should capture taste (>= 0.35)",
            legacyHitRate >= 0.35,
        )

        // 3. Warm start (>= 10 local positive events, no legacy history needed)
        val warmEvents = buildList {
            for (g in listOf(0, 4)) {
                for (a in 0 until ARTISTS_PER_GENRE) {
                    add(
                        ListenSignal(
                            songId = songId(g, a, 1),
                            occurredAtMs = BASE_NOW_MS - (3L + a) * DAY_MS,
                            heardMs = 200_000L,
                            earlySkip = false,
                            outcome = ListenOutcome.COMPLETED,
                        ),
                    )
                    if (a < 5) {
                        add(
                            ListenSignal(
                                songId = songId(g, a, 2),
                                occurredAtMs = BASE_NOW_MS - (5L + a) * DAY_MS,
                                heardMs = 0L,
                                earlySkip = false,
                                outcome = ListenOutcome.ADD_TO_PLAYLIST,
                            ),
                        )
                    }
                }
            }
        }
        val warmResult = DailyRecommendationRanker.rankWithAffinity(
            RankInput(
                serverId = server,
                folderKey = "all",
                day = BASE_DAY,
                nowMs = BASE_NOW_MS,
                manualOrdinal = 0,
                songs = catalog,
                events = warmEvents,
            ),
        )
        val warmHitRate = warmResult.songs.count { it.primaryGenre in preferredGenres }.toDouble() / warmResult.songs.size
        assertEquals(SLATE_SIZE, warmResult.songs.size)
        assertTrue(
            "Warm-start preferred hit rate ($warmHitRate) must be >= 0.40",
            warmHitRate >= 0.40,
        )
        assertTrue(
            "Warm-start preferred hit rate ($warmHitRate) must outperform zero-signal baseline (${zeroSignalMetrics.preferredHitRateOverall})",
            warmHitRate > zeroSignalMetrics.preferredHitRateOverall,
        )
        assertTrue(
            "Warm-start must build non-empty genre affinity for preferred genres",
            preferredGenres.all { genre ->
                (warmResult.genreAffinity["genre:${genre.lowercase()}"] ?: 0.0) > 0.0
            },
        )
    }

    @Test
    fun replayBenchmarkIsDeterministicAndDetectsCooldownWeightRegression() {
        val catalog = buildSyntheticCatalog()
        val starred = catalog.take(40).map(Song::id).toSet()
        val songs = catalog.map { if (it.id in starred) it.copy(isStarred = true) else it }
        val preferredGenres = setOf(GENRES[0], GENRES[1])

        val run1 = runReplayEvaluation(
            songs = songs,
            initialEvents = emptyList(),
            preferredGenres = preferredGenres,
            dislikedSongIds = emptySet(),
            days = 7,
            weights = DailyRecommendationWeights(),
            simulateDailyFeedback = false,
        )
        val run2 = runReplayEvaluation(
            songs = songs,
            initialEvents = emptyList(),
            preferredGenres = preferredGenres,
            dislikedSongIds = emptySet(),
            days = 7,
            weights = DailyRecommendationWeights(),
            simulateDailyFeedback = false,
        )
        assertEquals("Multi-day replay must be strictly deterministic", run1.dailySongIds, run2.dailySongIds)
        assertEquals("Default weights must enforce 0% 30-day repeat rate", 0, run1.repeatsWithin30Days)

        val noCooldownRun = runReplayEvaluation(
            songs = songs,
            initialEvents = emptyList(),
            preferredGenres = preferredGenres,
            dislikedSongIds = emptySet(),
            days = 7,
            weights = DailyRecommendationWeights(exposureCooldownDays = 0, exposureRecoveryDays = 0),
            simulateDailyFeedback = false,
        )
        assertTrue(
            "Disabling cooldown must surface measurable repeats so regressions cannot go unnoticed",
            noCooldownRun.repeatsWithin30Days > 0,
        )
    }

    private data class ReplayEvaluationMetrics(
        val dailySongIds: List<List<String>>,
        val totalSlots: Int,
        val repeatsWithin30Days: Int,
        val dislikedHits: Int,
        val maxArtistPerDay: Int,
        val maxAlbumPerDay: Int,
        val maxGenrePerDay: Int,
        val adjacentSameArtistViolations: Int,
        val uniqueSongsRecommended: Int,
        val preferredHitRateFirst7Days: Double,
        val preferredHitRateOverall: Double,
    ) {
        val repeatRate30Days: Double
            get() = if (totalSlots == 0) 0.0 else repeatsWithin30Days.toDouble() / totalSlots
    }

    private fun runReplayEvaluation(
        songs: List<Song>,
        initialEvents: List<ListenSignal>,
        preferredGenres: Set<String>,
        dislikedSongIds: Set<String>,
        days: Int,
        weights: DailyRecommendationWeights,
        simulateDailyFeedback: Boolean,
    ): ReplayEvaluationMetrics {
        val lastExposedDay = mutableMapOf<String, Long>()
        val events = initialEvents.toMutableList()
        val dailySongIds = mutableListOf<List<String>>()
        val allRecommendedIds = mutableSetOf<String>()

        var totalSlots = 0
        var repeatsWithin30Days = 0
        var dislikedHits = 0
        var maxArtistPerDay = 0
        var maxAlbumPerDay = 0
        var maxGenrePerDay = 0
        var adjacentSameArtistViolations = 0
        var preferredHitsFirst7Days = 0
        var slotsFirst7Days = 0
        var preferredHitsOverall = 0

        for (dayOffset in 0 until days) {
            val currentDay = BASE_DAY + dayOffset
            val currentNowMs = BASE_NOW_MS + dayOffset * DAY_MS

            val recentExposureDaysAgo = buildMap {
                for ((id, exposedDay) in lastExposedDay) {
                    val daysAgo = (currentDay - exposedDay).toInt()
                    if (daysAgo in 1..EXPOSURE_WINDOW_DAYS) {
                        put(id, daysAgo)
                    }
                }
            }

            val result = DailyRecommendationRanker.rankWithAffinity(
                RankInput(
                    serverId = server,
                    folderKey = "all",
                    day = currentDay,
                    nowMs = currentNowMs,
                    manualOrdinal = 0,
                    songs = songs,
                    events = events.toList(),
                    exposedIds = recentExposureDaysAgo.keys,
                    weights = weights,
                    recentExposureDaysAgo = recentExposureDaysAgo,
                ),
            )

            val slate = result.songs
            val ids = slate.map(Song::id)
            assertEquals("No duplicate song IDs within a single day slate", ids.size, ids.toSet().size)
            dailySongIds += ids
            allRecommendedIds += ids
            totalSlots += slate.size

            for (song in slate) {
                val daysAgo = recentExposureDaysAgo[song.id]
                if (daysAgo != null && daysAgo in 1..30) {
                    repeatsWithin30Days++
                }
                if (song.id in dislikedSongIds) {
                    dislikedHits++
                }
                val isPreferred = song.primaryGenre in preferredGenres
                if (isPreferred) {
                    preferredHitsOverall++
                    if (dayOffset < 7) preferredHitsFirst7Days++
                }
                if (dayOffset < 7) slotsFirst7Days++
            }

            maxArtistPerDay = maxOf(
                maxArtistPerDay,
                slate.mapNotNull { it.artistId }.groupingBy { it }.eachCount().values.maxOrNull() ?: 0,
            )
            maxAlbumPerDay = maxOf(
                maxAlbumPerDay,
                slate.mapNotNull { it.albumId }.groupingBy { it }.eachCount().values.maxOrNull() ?: 0,
            )
            maxGenrePerDay = maxOf(
                maxGenrePerDay,
                slate.flatMap { it.genres }.groupingBy { it }.eachCount().values.maxOrNull() ?: 0,
            )
            adjacentSameArtistViolations += slate.zipWithNext().count { (a, b) ->
                a.artistId != null && a.artistId == b.artistId
            }

            if (simulateDailyFeedback) {
                // User completes up to 2 preferred-genre recommendations and early-skips 1 non-preferred track.
                slate.filter { it.primaryGenre in preferredGenres }.take(2).forEachIndexed { idx, song ->
                    events += ListenSignal(
                        songId = song.id,
                        occurredAtMs = currentNowMs + (idx + 1) * 60_000L,
                        heardMs = song.durationMs,
                        earlySkip = false,
                        outcome = ListenOutcome.COMPLETED,
                    )
                }
                slate.firstOrNull { it.primaryGenre !in preferredGenres }?.let { skipped ->
                    events += ListenSignal(
                        songId = skipped.id,
                        occurredAtMs = currentNowMs + 5 * 60_000L,
                        heardMs = 2_000L,
                        earlySkip = true,
                        outcome = ListenOutcome.EARLY_SKIP,
                    )
                }
            }

            for (song in slate) {
                lastExposedDay[song.id] = currentDay
            }
        }

        return ReplayEvaluationMetrics(
            dailySongIds = dailySongIds,
            totalSlots = totalSlots,
            repeatsWithin30Days = repeatsWithin30Days,
            dislikedHits = dislikedHits,
            maxArtistPerDay = maxArtistPerDay,
            maxAlbumPerDay = maxAlbumPerDay,
            maxGenrePerDay = maxGenrePerDay,
            adjacentSameArtistViolations = adjacentSameArtistViolations,
            uniqueSongsRecommended = allRecommendedIds.size,
            preferredHitRateFirst7Days = if (slotsFirst7Days == 0) 0.0 else preferredHitsFirst7Days.toDouble() / slotsFirst7Days,
            preferredHitRateOverall = if (totalSlots == 0) 0.0 else preferredHitsOverall.toDouble() / totalSlots,
        )
    }

    private fun buildSyntheticCatalog(): List<Song> = buildList(GENRES.size * ARTISTS_PER_GENRE * SONGS_PER_ARTIST) {
        for (g in GENRES.indices) {
            val genre = GENRES[g]
            for (a in 0 until ARTISTS_PER_GENRE) {
                val arId = artistId(g, a)
                val arName = "Artist $genre #$a"
                for (t in 0 until SONGS_PER_ARTIST) {
                    val alIndex = t / 2
                    val alId = "album-g$g-a$a-al$alIndex"
                    add(
                        Song(
                            id = songId(g, a, t),
                            serverId = server,
                            title = "Track $genre $a-$t",
                            albumId = alId,
                            albumTitle = "Album $genre $a-$alIndex",
                            displayArtist = arName,
                            artistId = arId,
                            artists = persistentListOf(ArtistRef(id = arId, name = arName)),
                            genres = persistentListOf(genre),
                            year = 1980 + ((g * 3 + a * 2 + t) % 45),
                            durationMs = 195_000L + (t * 8_000L),
                            createdAtEpochMs = BASE_NOW_MS - ((g * 20L + a * 5L + t) * DAY_MS),
                            bpm = 78 + (g * 5) + (t * 2),
                        ),
                    )
                }
            }
        }
    }

    private fun artistId(genreIndex: Int, artistIndex: Int): String = "artist-g$genreIndex-a$artistIndex"

    private fun songId(genreIndex: Int, artistIndex: Int, trackIndex: Int): String =
        "song-g%02d-a%02d-t%02d".format(genreIndex, artistIndex, trackIndex)

    private companion object {
        const val DAY_MS = 86_400_000L
        const val BASE_DAY = 20_200L
        const val BASE_NOW_MS = BASE_DAY * DAY_MS + 12 * 3_600_000L
        const val REPLAY_DAYS = 35
        const val EXPOSURE_WINDOW_DAYS = 45
        const val SLATE_SIZE = 24
        const val ARTISTS_PER_GENRE = 10
        const val SONGS_PER_ARTIST = 10

        val GENRES = listOf(
            "Jazz",
            "City Pop",
            "Indie Rock",
            "Electronic",
            "Ambient",
            "Post-Rock",
            "Soul",
            "Folk",
            "Hip-Hop",
            "Classical",
            "Synthwave",
            "Bossa Nova",
        )
    }
}
