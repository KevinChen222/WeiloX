package com.amplayer.navidrome.ui.home

import com.amplayer.navidrome.core.database.HomeTopPickAlbumCandidate
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.HomeShelfItem
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeTopPicksSelectorTest {

    private val serverId = ServerId("local:library")
    private val dayMs = 24L * 60L * 60L * 1_000L
    private val nowMs = 1_745_000_000_000L
    private val epochDay = 20_200L

    private fun candidate(
        id: String,
        title: String = "Album $id",
        artistId: String? = "art-$id",
        displayArtist: String = "Artist $id",
        coverArtId: String? = "cov-$id",
        genres: List<String> = emptyList(),
        songCount: Int = 10,
        playCount: Long = 0L,
        isStarred: Boolean = false,
        createdAtEpochMs: Long? = nowMs - 90L * dayMs,
        trackedSongCount: Int = songCount,
        ratedSongCount: Int = 0,
        ratingSum: Int = 0,
        highRatedSongCount: Int = 0,
        lowRatedSongCount: Int = 0,
        starredSongCount: Int = 0,
        songPlayCountSum: Long = playCount,
        recent30dEffectivePlays: Int = 0,
        recent24hPlays: Int = 0,
        lastPlayedAtEpochMs: Long? = null,
    ): HomeTopPickAlbumCandidate = HomeTopPickAlbumCandidate(
        album = Album(
            id = id,
            serverId = serverId,
            title = title,
            displayArtist = displayArtist,
            artistId = artistId,
            coverArtId = coverArtId,
            genres = persistentListOf(*genres.toTypedArray()),
            songCount = songCount,
            playCount = playCount,
            isStarred = isStarred,
            createdAtEpochMs = createdAtEpochMs,
        ),
        trackedSongCount = trackedSongCount,
        ratedSongCount = ratedSongCount,
        ratingSum = ratingSum,
        highRatedSongCount = highRatedSongCount,
        lowRatedSongCount = lowRatedSongCount,
        starredSongCount = starredSongCount,
        songPlayCountSum = songPlayCountSum,
        recent30dEffectivePlays = recent30dEffectivePlays,
        recent24hPlays = recent24hPlays,
        lastPlayedAtEpochMs = lastPlayedAtEpochMs,
    )

    @Test
    fun bayesianSmoothingPrefersFull45StarAlbumOverSingle5StarTrack() {
        val fullAlbum = candidate(
            id = "full-45",
            songCount = 12,
            ratedSongCount = 12,
            ratingSum = 54, // avg 4.5 across 12 songs
            highRatedSongCount = 12,
        )
        val singleFiveStar = candidate(
            id = "single-5",
            songCount = 12,
            ratedSongCount = 1,
            ratingSum = 5, // avg 5.0 across 1 song
            highRatedSongCount = 1,
        )

        val fullScore = HomeTopPicksSelector.computeBaseScore(fullAlbum)
        val singleScore = HomeTopPicksSelector.computeBaseScore(singleFiveStar)
        assertTrue(
            "12x 4.5★ album ($fullScore) must outscore 1x 5★ track ($singleScore)",
            fullScore > singleScore,
        )
    }

    @Test
    fun lowRatingPenaltyAnd24hAndRecentTop2CooldownDemoteAlbums() {
        val clean = candidate(id = "clean", playCount = 10, recent30dEffectivePlays = 5)
        val lowRated = candidate(
            id = "low",
            playCount = 10,
            recent30dEffectivePlays = 5,
            ratedSongCount = 6,
            ratingSum = 8,
            lowRatedSongCount = 6,
        )
        val cooled24h = candidate(
            id = "cool24",
            playCount = 10,
            recent30dEffectivePlays = 5,
            recent24hPlays = 4,
            lastPlayedAtEpochMs = nowMs - 2L * 3_600_000L,
        )

        val cleanScore = HomeTopPicksSelector.computeBaseScore(clean)
        val lowScore = HomeTopPicksSelector.computeBaseScore(lowRated)
        val cool24Score = HomeTopPicksSelector.computeBaseScore(cooled24h)
        val recentTop2Score = HomeTopPicksSelector.computeBaseScore(clean, recentTopAlbumIds = setOf("clean"))

        assertTrue(cleanScore > lowScore + 2.0)
        assertTrue(cleanScore > cool24Score + 1.0)
        assertTrue(cleanScore > recentTop2Score + 1.0)
    }

    @Test
    fun selectsAllFiveSemanticBucketsWithExpectedEyebrowsAndAvoidsRecentTop2InHeavyRotation() {
        val pool = listOf(
            // Bucket 1: Top Rated (slot 1) & Favorite (slot 2)
            candidate(
                id = "top-rated",
                genres = listOf("Jazz"),
                ratedSongCount = 10,
                ratingSum = 48,
                highRatedSongCount = 10,
                playCount = 12,
            ),
            candidate(
                id = "fav-only",
                genres = listOf("Electronic"),
                isStarred = true,
                starredSongCount = 6,
                playCount = 8,
            ),
            // Bucket 2: Heavy Rotation — recentTop2 should be skipped in favor of heavy-1 & heavy-2
            candidate(
                id = "recent-top-1",
                playCount = 200,
                recent30dEffectivePlays = 50,
                recent24hPlays = 6,
                lastPlayedAtEpochMs = nowMs - 1_000L,
            ),
            candidate(
                id = "heavy-1",
                playCount = 80,
                recent30dEffectivePlays = 24,
                lastPlayedAtEpochMs = nowMs - 3L * dayMs,
            ),
            candidate(
                id = "heavy-2",
                playCount = 55,
                recent30dEffectivePlays = 16,
                lastPlayedAtEpochMs = nowMs - 4L * dayMs,
            ),
            // Bucket 3: Rediscover (>30d unplayed + high playCount)
            candidate(
                id = "rediscover-1",
                playCount = 18,
                lastPlayedAtEpochMs = nowMs - 75L * dayMs,
            ),
            // Bucket 4: Newly Added (<=14d)
            candidate(
                id = "new-1",
                createdAtEpochMs = nowMs - 3L * dayMs,
            ),
            // Bucket 5: Genre/Artist Explore (matches Jazz / Electronic, low plays)
            candidate(
                id = "explore-jazz",
                genres = listOf("Jazz"),
                playCount = 1,
                createdAtEpochMs = nowMs - 60L * dayMs,
            ),
            candidate(
                id = "explore-electronic-no-genre-fallback",
                artistId = "art-fav-only",
                displayArtist = "Artist fav-only",
                genres = emptyList(),
                playCount = 0,
                createdAtEpochMs = nowMs - 60L * dayMs,
            ),
        )

        val picks = HomeTopPicksSelector.select(
            candidates = pool,
            nowMs = nowMs,
            localDateEpochDay = epochDay,
            recentTopAlbumIds = setOf("recent-top-1"),
        )

        assertEquals(8, picks.size)
        val byId = picks.associateBy { it.id }
        assertEquals(HomeShelfItem.EYEBROW_TOP_RATED, byId["top-rated"]?.eyebrow)
        assertEquals(HomeShelfItem.EYEBROW_FAVORITE, byId["fav-only"]?.eyebrow)
        assertEquals(HomeShelfItem.EYEBROW_HEAVY_ROTATION, byId["heavy-1"]?.eyebrow)
        assertEquals(HomeShelfItem.EYEBROW_HEAVY_ROTATION, byId["heavy-2"]?.eyebrow)
        assertEquals(HomeShelfItem.EYEBROW_REDISCOVER, byId["rediscover-1"]?.eyebrow)
        assertEquals(HomeShelfItem.EYEBROW_NEWLY_ADDED, byId["new-1"]?.eyebrow)
        assertEquals("JAZZ", byId["explore-jazz"]?.eyebrow)
        assertEquals(HomeShelfItem.EYEBROW_DISCOVER, byId["explore-electronic-no-genre-fallback"]?.eyebrow)
        assertFalse("Top Recently Played album should not hijack Heavy Rotation slots", "recent-top-1" in byId)
    }

    @Test
    fun enforcesStrictDeduplicationOnAlbumIdCoverArtIdAndMaxTwoPerArtist() {
        val pool = listOf(
            candidate(id = "a1", artistId = "same-artist", coverArtId = "cov-1", isStarred = true, playCount = 50),
            candidate(id = "a1", artistId = "same-artist", coverArtId = "cov-1", isStarred = true, playCount = 50),
            candidate(id = "a2", artistId = "same-artist", coverArtId = "cov-2", isStarred = true, playCount = 35),
            candidate(id = "a3", artistId = "same-artist", coverArtId = "cov-3", isStarred = true, playCount = 30),
            candidate(id = "dup-cover", artistId = "other-artist-1", coverArtId = "cov-1", isStarred = false, playCount = 10),
            candidate(id = "b1", artistId = "other-artist-2", coverArtId = "cov-4", playCount = 10),
            candidate(id = "b2", artistId = "other-artist-3", coverArtId = "cov-5", playCount = 8),
        )

        val picks = HomeTopPicksSelector.select(
            candidates = pool,
            nowMs = nowMs,
            localDateEpochDay = epochDay,
        )

        val albums = picks.filterIsInstance<HomeShelfItem.Album>().map { it.album }
        assertEquals("Album IDs must be unique", albums.size, albums.map { it.id }.toSet().size)
        assertEquals(
            "Non-blank coverArtIds must be unique",
            albums.mapNotNull { it.coverArtId }.size,
            albums.mapNotNull { it.coverArtId }.toSet().size,
        )
        assertTrue(
            "No artist may appear more than twice",
            albums.groupingBy { it.artistId }.eachCount().values.all { it <= 2 },
        )
        assertFalse("Duplicate cover album must be excluded", albums.any { it.id == "dup-cover" })
        assertEquals(2, albums.count { it.artistId == "same-artist" })
    }

    @Test
    fun sameDayOrderIsDeterministicWhileNextDayAndRefreshSeedReRank() {
        val pool = (1..24).map { idx ->
            candidate(
                id = "alb-$idx",
                genres = listOf(if (idx % 2 == 0) "Indie" else "Rock"),
                playCount = 10L,
                recent30dEffectivePlays = 4,
            )
        }

        val run1 = HomeTopPicksSelector.select(pool, nowMs, localDateEpochDay = epochDay, refreshSeed = 0)
        val run2 = HomeTopPicksSelector.select(pool, nowMs, localDateEpochDay = epochDay, refreshSeed = 0)
        assertEquals("Same day + same seed must be 100% deterministic", run1.map { it.id }, run2.map { it.id })

        val nextDay = HomeTopPicksSelector.select(pool, nowMs + dayMs, localDateEpochDay = epochDay + 1, refreshSeed = 0)
        val refreshed = HomeTopPicksSelector.select(pool, nowMs, localDateEpochDay = epochDay, refreshSeed = 1)
        assertNotEquals("Next day jitter should rotate closely scored candidates", run1.map { it.id }, nextDay.map { it.id })
        assertNotEquals("Pull-to-refresh seed should trigger re-ranking", run1.map { it.id }, refreshed.map { it.id })
    }

    @Test
    fun coldStartAndSmallLibraryDegradeGracefullyWithoutEmptyOrDuplicateCards() {
        // Cold start: zero plays, zero ratings, zero stars, 12 albums (some missing covers)
        val coldStartPool = (1..12).map { idx ->
            candidate(
                id = "cold-$idx",
                coverArtId = if (idx <= 8) "cov-cold-$idx" else null,
                genres = if (idx % 3 == 0) listOf("Classical") else emptyList(),
                createdAtEpochMs = nowMs - (idx * 5L) * dayMs,
            )
        }
        val coldPicks = HomeTopPicksSelector.select(coldStartPool, nowMs, localDateEpochDay = epochDay)
        assertEquals(8, coldPicks.size)
        assertTrue(
            "Cold start prioritizes albums with valid artwork",
            coldPicks.filterIsInstance<HomeShelfItem.Album>().all { !it.album.coverArtId.isNullOrBlank() },
        )

        // Small library (< 6 albums): returns exact count without duplicates
        val tinyPool = (1..3).map { idx ->
            candidate(id = "tiny-$idx", coverArtId = "cov-tiny-$idx")
        }
        val tinyPicks = HomeTopPicksSelector.select(tinyPool, nowMs, localDateEpochDay = epochDay)
        assertEquals(3, tinyPicks.size)
        assertEquals(3, tinyPicks.map { it.id }.toSet().size)
    }

    @Test
    fun selectsFrom200CandidatesWithin15msPerformanceBudget() {
        val pool = (1..200).map { idx ->
            candidate(
                id = "perf-$idx",
                artistId = "artist-${idx % 75}",
                coverArtId = "cov-perf-$idx",
                genres = listOf("Genre${idx % 12}"),
                playCount = (idx % 40).toLong(),
                isStarred = idx % 17 == 0,
                createdAtEpochMs = nowMs - (idx % 60).toLong() * dayMs,
                ratedSongCount = if (idx % 5 == 0) 6 else 0,
                ratingSum = if (idx % 5 == 0) 24 + (idx % 6) else 0,
                highRatedSongCount = if (idx % 5 == 0) 5 else 0,
                recent30dEffectivePlays = idx % 15,
                recent24hPlays = if (idx % 25 == 0) 2 else 0,
                lastPlayedAtEpochMs = nowMs - (idx % 90).toLong() * dayMs,
            )
        }

        // Warm up JIT once, then verify median runtime well below 15ms.
        repeat(5) {
            HomeTopPicksSelector.select(pool, nowMs, localDateEpochDay = epochDay, refreshSeed = it)
        }
        val durationsMs = (1..10).map { iter ->
            val startNs = System.nanoTime()
            val picks = HomeTopPicksSelector.select(pool, nowMs, localDateEpochDay = epochDay, refreshSeed = iter)
            assertEquals(8, picks.size)
            (System.nanoTime() - startNs) / 1_000_000.0
        }.sorted()
        val medianMs = durationsMs[durationsMs.size / 2]
        assertTrue("Expected median Top Picks selection < 15ms, got ${medianMs}ms", medianMs < 15.0)
    }
}
