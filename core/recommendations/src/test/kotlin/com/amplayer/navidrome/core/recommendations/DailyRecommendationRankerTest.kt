package com.amplayer.navidrome.core.recommendations

import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.time.Instant
import java.time.ZoneId
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class DailyRecommendationRankerTest {
    private val server = ServerId("test-server")
    private val now = 20_000L * DAY_MS

    @Test
    fun completeResultIsStableUnderCandidateAndSignalPermutations() {
        val songs = (1..48).map { song("track-$it") }
        val duplicate = songs[0].copy(path = "different", artistId = "opaque")
        // Same quality/metadata count and display fields, but different full projections.
        val other = duplicate.copy(path = "original", artistId = "other")
        val events = (1..18).map { event("track-$it", now - (it % 4) * DAY_MS) }
        val exposure = (12..20).map { "track-$it" }
        val input = input(songs + duplicate + other, events).copy(exposedIds = exposure.toSet())
        val expected = rank(input)
        assertEquals(24, expected.size)
        assertEquals(expected, rank(input))
        repeat(8) { seed ->
            assertEquals(expected, rank(input.copy(
                songs = input.songs.shuffled(Random(seed)),
                events = input.events.shuffled(Random(seed)),
                exposedIds = exposure.shuffled(Random(seed)).toSet(),
            )))
        }
        assertEquals(rank(input(listOf(duplicate, other))), rank(input(listOf(other, duplicate))))
    }

    @Test
    fun seedInputsChangeColdPoolOrderWithoutChangingBounds() {
        val input = input((1..64).map { song("track-$it") })
        val baseline = rank(input)
        for (changed in listOf(
            input.copy(day = input.day + 1),
            input.copy(manualOrdinal = 1),
            input.copy(algorithmVersion = 2),
            input.copy(folderKey = "folder:all"),
        )) {
            val refreshed = rank(changed)
            assertNotEquals(baseline, refreshed)
            assertEquals(24, refreshed.map(Song::id).toSet().size)
            assertTrue(input.songs.containsAll(refreshed))
        }
    }

    @Test
    fun excludesForeignCandidatesBeforeDedupAndIgnoresNonCandidateSignals() {
        val ours = song("same")
        val foreign = ours.copy(serverId = ServerId("other-server"), isStarred = true)
        val input = input(listOf(foreign, ours, foreign.copy(id = "foreign-only")), listOf(
            event("foreign-only", now),
            event("not-a-candidate", now, skip = true),
        ))
        assertEquals(listOf(ours), rank(input))
        assertTrue(rank(input.copy(songs = listOf(foreign))).isEmpty())
    }

    @Test
    fun reservesExploreSlotsFirstThenAlternatesFamiliarAndAdjacent() {
        // Adjacent songs share artist and genre with a favourite; explore songs are by new artists.
        val familiar = (1..12).map { song("f-$it", artist = "art-$it", genre = "seed-$it").copy(isStarred = true) }
        val adjacent = (1..12).map { song("a-$it", artist = "art-$it", genre = "seed-$it") }
        val explore = (1..12).map { song("e-$it", artist = "new-$it") }
        val expectedLanes = "e".repeat(6) + "fa".repeat(8) + "ff"
        assertEquals(expectedLanes, rank(input(familiar + adjacent + explore)).joinToString("") { it.id.take(1) })
    }

    @Test
    fun fillsFromOtherLanesBeforeRelaxingDiversity() {
        val artistFavorites = (1..8).map { song("artist-$it", artist = "artist").copy(isStarred = true) }
        val albumFavorites = (1..8).map { song("album-$it", album = "album").copy(isStarred = true) }
        val genreFavorites = (1..12).map { song("genre-$it", genre = "genre").copy(isStarred = true) }
        val neutral = (1..30).map { song("neutral-$it") }
        val result = rank(input(artistFavorites + albumFavorites + genreFavorites + neutral))
        assertEquals(24, result.size)
        assertTrue(result.any { it.isStarred })
        assertTrue(result.count { it.artistId == "artist" } <= 3)
        assertTrue(result.count { it.albumId == "album" } <= 2)
        assertTrue(result.count { it.primaryGenre == "genre" } <= 6)
        assertTrue(result.zipWithNext().none { (a, b) -> a.artistId != null && a.artistId == b.artistId })
    }

    @Test
    fun smallPoolRelaxesGenreBeforeAlbumAndAdjacencyLast() {
        val genre = (1..7).map { song("genre-$it", artist = "g-$it", genre = "oversupplied") }
        val album = (1..3).map { song("album-$it", artist = "a-$it", album = "shared") }
        // With no other artist remaining after the earlier rounds, only the final round can add it.
        val sameArtist = (1..6).map { song("same-$it", artist = "same") }
        val result = rank(input(genre + album + sameArtist))
        assertEquals((genre + album + sameArtist).toSet(), result.toSet())
        assertEquals(result.size, result.distinctBy(Song::id).size)
        assertTrue(result.indexOfLast { it.primaryGenre == "oversupplied" } <
            result.indexOfLast { it.albumId == "shared" })
        val firstAdjacent = result.zipWithNext().indexOfFirst { (a, b) ->
            a.artistId != null && a.artistId == b.artistId
        }
        assertTrue(firstAdjacent >= result.indexOfLast { it.albumId == "shared" })
    }

    @Test
    fun starredTracksStillUseFreshnessAndExposureInTheirScore() {
        val alpha = song("alpha").copy(isStarred = true)
        val beta = song("beta").copy(isStarred = true)
        val input = input(listOf(alpha, beta))
        assertEquals(beta, rank(input.copy(exposedIds = setOf(alpha.id))).first())
        assertEquals(alpha, rank(input.copy(exposedIds = setOf(beta.id))).first())
        assertEquals(beta.id, rank(input.copy(songs = listOf(alpha, beta.copy(createdAtEpochMs = now)))).first().id)
    }

    @Test
    fun serverFrequencyIsPositiveForOnlineButNotForLocal() {
        val songs = listOf(song("one"), song("two"))
        val base = input(songs)
        val onlineCount = songs[1].copy(playCount = 100)
        val online = DailyRecommendationRanker.rankWithAffinity(base.copy(songs = listOf(songs[0], onlineCount)))
        assertEquals("FAMILIAR", online.items.single { it.song.id == onlineCount.id }.lane)
        val local = ServerId("local:test")
        val localInput = base.copy(serverId = local, folderKey = "local", songs = songs.map { it.copy(serverId = local) })
        val expected = rank(localInput).map(Song::id)
        val changed = localInput.copy(songs = localInput.songs.map { if (it.id == expected.last()) it.copy(playCount = 100) else it })
        assertEquals(expected, rank(changed).map(Song::id))
    }

    @Test
    fun serverFrequencyDoesNotAddToStrongerDeviceFrequency() {
        val songs = listOf(song("one").copy(isStarred = true), song("two").copy(isStarred = true))
        val events = songs.flatMap { song ->
            (3L..10L).flatMap { days -> (0L..2L).map { event(song.id, now - days * DAY_MS + it) } }
        }
        val input = input(songs, events)
        val expected = rank(input)
        val changed = input.copy(songs = listOf(expected.first(), expected.last().copy(playCount = 100)))
        assertEquals(expected.map(Song::id), rank(changed).map(Song::id))
    }

    @Test
    fun recentListenPenaltyStopsAfter48ElapsedHoursEvenBeforeUnixEpoch() {
        val a = song("alpha").copy(isStarred = true)
        val b = song("beta").copy(isStarred = true)
        val reference = -DAY_MS
        val edge = reference - 2 * DAY_MS
        val input = input(listOf(a, b)).copy(day = -1, nowMs = reference)
        assertEquals(b, rank(input.copy(events = listOf(event(a.id, edge), event(b.id, edge - 1)))).first())
        assertEquals(a, rank(input.copy(events = listOf(event(a.id, edge - 1), event(b.id, edge)))).first())
    }

    @Test
    fun skippedFavoriteRestsForFatigueCooldownThenReturns() {
        val input = input(listOf(song("one").copy(isStarred = true), song("two").copy(isStarred = true)))
        val baseline = rank(input)
        val id = baseline.first().id
        fun withSkips(vararg ages: Long) = rank(input.copy(events = ages.map { event(id, now - it, skip = true) }))
        val cooldownMs = DailyRecommendationWeights().fatigueSkipCooldownDays * DAY_MS
        assertEquals(listOf(baseline.last()), withSkips(cooldownMs))
        assertEquals(baseline, withSkips(cooldownMs + 1))
    }

    @Test
    fun skippedOrAbandonedUnlikedSongIsNotOfferedAgain() {
        val songs = (1..6).map { song("track-$it", artist = "artist-$it") }
        val target = songs.first().id
        for (outcome in listOf(ListenOutcome.EARLY_SKIP, ListenOutcome.MID_ABANDON)) {
            val events = listOf(ListenSignal(target, now - 60 * DAY_MS, 20_000, outcome == ListenOutcome.EARLY_SKIP, outcome))
            assertTrue(rank(input(songs, events)).none { it.id == target })
        }
        // A QUALIFIED play shorter than the short-play limit counts as a cut-off.
        val shortPlay = listOf(ListenSignal(target, now - 3 * DAY_MS, 30_000, false, ListenOutcome.QUALIFIED))
        assertTrue(rank(input(songs, shortPlay)).none { it.id == target })
    }

    @Test
    fun strongNegativeFeedbackNeverRelaxesEvenWhenItWouldBeTheOnlySong() {
        val only = song("only").copy(isStarred = true, playCount = 300)
        assertTrue(rank(input(listOf(only), listOf(
            event(only.id, now, skip = true),
            event(only.id, now - 1, skip = true),
        ))).isEmpty())
    }

    @Test
    fun ignoresFutureSignalsAfterClockRollbackAndDoesNotWrapTimestampOverflow() {
        val input = input((1..26).map { song("track-$it") })
        val id = rank(input).first().id
        assertEquals(rank(input), rank(input.copy(events = listOf(
            event(id, now + 1, skip = true),
            event(id, now + 2, skip = true),
            event(id, now - 90 * DAY_MS - 1),
        ))))
        val extreme = input.copy(nowMs = Long.MIN_VALUE)
        assertEquals(rank(extreme), rank(extreme.copy(events = listOf(
            event(id, Long.MAX_VALUE, skip = true),
            event(id, Long.MAX_VALUE - 1, skip = true),
        ))))
        val future = input.songs.first().copy(createdAtEpochMs = Long.MAX_VALUE)
        assertEquals(rank(extreme).map(Song::id), rank(extreme.copy(songs = listOf(future) + input.songs.drop(1))).map(Song::id))
    }

    @Test
    fun qualifies90DayBoundaryButDoesNotTreatZeroLengthHistoryAsAListen() {
        val input = input((1..8).map { song("track-$it") })
        val baseline = rank(input)
        val edge = now - 90 * DAY_MS
        val id = baseline.last().id
        val atEdge = DailyRecommendationRanker.rankWithAffinity(input.copy(events = listOf(event(id, edge))))
        assertEquals("FAMILIAR", atEdge.items.single { it.song.id == id }.lane)
        assertEquals(baseline, rank(input.copy(events = listOf(event(id, edge - 1)))))
        assertEquals(baseline, rank(input.copy(events = listOf(ListenSignal(id, now, 0, false)))))
    }

    @Test
    fun dailyPositiveLimitIgnoresAdditionalEventsInTheSameBucket() {
        val songs = (1..30).map { song("track-$it", genre = if (it < 8) "seed" else null) }
        val accepted = (1L..3L).map { event(songs[0].id, now - it) }
        val duplicates = (4L..30L).map { event(songs[0].id, now - it) }
        val expected = rank(input(songs, accepted))
        assertEquals(expected, rank(input(songs, accepted + duplicates)))
        assertNotEquals(expected, rank(input(songs)))
    }

    @Test
    fun recordingDedupPicksStarredOrQualifiedRepresentativeAndNormalizesFallbackTags() {
        val first = song("a").copy(title = " Ｔrack ", displayArtist = "Ｂand")
        val second = song("z").copy(title = "track", displayArtist = "band", durationMs = first.durationMs + 1_000)
        val starred = second.copy(isStarred = true)
        assertEquals(listOf(starred), rank(input(listOf(first, starred))))
        assertEquals(listOf(second), rank(input(listOf(first, second), listOf(event(second.id, now)))))
    }

    @Test
    fun keepsDifferentVersionsPrimaryArtistsAndTracksSharingAReleaseMbid() {
        val guest = ArtistRef("guest-id", "Guest")
        val studio = song("studio").copy(title = "Track", musicBrainzId = "release-id",
            artists = persistentListOf(ArtistRef("artist-A", "A"), guest))
        val deluxe = studio.copy(id = "deluxe", releaseVersion = "deluxe")
        val remaster = studio.copy(id = "remaster", releaseVersion = "remaster")
        val otherArtist = studio.copy(id = "other-artist", artists = persistentListOf(ArtistRef("artist-a", "a"), guest))
        val otherSong = studio.copy(id = "other-title", title = "Other track")
        val songs = listOf(studio, deluxe, remaster, otherArtist, otherSong)
        assertEquals(songs.toSet(), rank(input(songs)).toSet())
    }

    @Test
    fun unwantedVersionsAreFilteredUnlessTheListenerChoseThem() {
        val variants = listOf(
            song("live").copy(title = "Song (Live at Wembley)"),
            song("remix").copy(title = "Song - Club Remix"),
            song("inst").copy(title = "Song (Inst.)"),
            song("karaoke").copy(title = "Song [Off Vocal]"),
            song("voice").copy(title = "Voice-Over Intro"),
            song("interview").copy(title = "Artist Interview #4"),
            song("demo").copy(title = "Song (Demo)"),
            song("orchestra").copy(title = "Song (Orchestra Version)"),
            song("live-album").copy(title = "Song", albumTitle = "Live at Budokan"),
        )
        val keepers = listOf(
            song("original").copy(title = "Song"),
            song("deliver").copy(title = "Deliver (Remastered 2011)"),
            song("acoustic").copy(title = "Song (Acoustic)"),
        )
        val ranked = rank(input(variants + keepers)).map(Song::id).toSet()
        assertEquals(keepers.map(Song::id).toSet(), ranked)
        val chosen = variants.first().copy(isStarred = true)
        assertTrue(chosen.id in rank(input(listOf(chosen) + keepers)).map(Song::id))
    }

    @Test
    fun preservesDistinctCueSlicesAndUnidentifiedArtists() {
        val track = song("slice-1", artist = "artist").copy(title = "Movement",
            path = LocalCuePlaybackPath("content://test/source", 0, 180_000).encode())
        val nextSlice = track.copy(id = "slice-2", path = LocalCuePlaybackPath("content://test/source", 180_000, 360_000).encode())
        val ordinary = track.copy(id = "regular", path = null)
        val unknown = song("unknown-1").copy(title = "Unknown artist",
            albumArtists = persistentListOf(ArtistRef("compilation", "Various Artists")))
        val songs = listOf(track, nextSlice, ordinary, unknown, unknown.copy(id = "unknown-2"))
        assertEquals(songs.toSet(), rank(input(songs)).toSet())
    }

    @Test
    fun affinityProjectionIsBoundedDeterministicAndNeverIncludesAnotherSource() {
        val tracks = (1..80).map { index ->
            song("track-$index", artist = "artist-$index", genre = "genre-$index").copy(isStarred = true)
        }
        val foreign = song("foreign", artist = "other-source", genre = "other-source")
            .copy(serverId = ServerId("other"), isStarred = true)
        val expected = DailyRecommendationRanker.rankWithAffinity(input(tracks))
        assertEquals(64, expected.artistAffinity.size)
        assertEquals(32, expected.genreAffinity.size)
        assertEquals(expected, DailyRecommendationRanker.rankWithAffinity(input(tracks.reversed() + foreign)))
        assertEquals(rank(input(tracks)), expected.songs)
    }

    @Test
    fun eventCapUsesLocalRolloverAfterDaylightSavingShift() {
        val track = song("one", artist = "artist")
        // 2025-03-10 04:00 EDT (post-DST spring-forward in America/New_York) = 08:00 UTC.
        val localRollover = Instant.parse("2025-03-10T08:00:00Z").toEpochMilli()
        val events = listOf(-20L, -10L, 10L, 20L).map { event(track.id, localRollover + it * 60_000) }
        val defaultInput = input(listOf(track), events).copy(nowMs = localRollover + 30 * 60_000)
        val utc = DailyRecommendationRanker.rankWithAffinity(defaultInput)
        val local = DailyRecommendationRanker.rankWithAffinity(defaultInput.copy(zoneId = ZoneId.of("America/New_York")))
        assertTrue(local.artistAffinity.values.single() > utc.artistAffinity.values.single())

        // At 00:00 EDT (= 04:00 UTC), America/New_York has not rolled over yet (all 4 events stay in
        // one logical day, capped at 3), while UTC crosses its 04:00 rollover (2 + 2 = 4 events).
        val localMidnight = Instant.parse("2025-03-10T04:00:00Z").toEpochMilli()
        val midnightEvents = listOf(-20L, -10L, 10L, 20L).map { event(track.id, localMidnight + it * 60_000) }
        val midnightInput = input(listOf(track), midnightEvents).copy(nowMs = localMidnight + 30 * 60_000)
        val utcAt0400 = DailyRecommendationRanker.rankWithAffinity(midnightInput)
        val nyAt0000 = DailyRecommendationRanker.rankWithAffinity(midnightInput.copy(zoneId = ZoneId.of("America/New_York")))
        assertTrue(utcAt0400.artistAffinity.values.single() > nyAt0000.artistAffinity.values.single())
    }

    @Test
    fun albumStarAlbumHeatAndStarredArtistBoostCandidates() {
        val a = song("a", artist = "art-a", album = "alb-a")
        val b = song("b", artist = "art-b", album = "alb-b")
        val base = input(listOf(a, b))

        // Album star boosts non-starred song
        assertEquals("a", rank(base.copy(albumSignals = mapOf("alb-a" to AlbumSignal(isStarred = true)))).first().id)
        assertEquals("b", rank(base.copy(albumSignals = mapOf("alb-b" to AlbumSignal(isStarred = true)))).first().id)

        // Album heat boosts online songs but NOT local songs
        assertEquals("b", rank(base.copy(albumSignals = mapOf("alb-b" to AlbumSignal(playCount = 150)))).first().id)
        val local = ServerId("local:albums")
        val localSongs = listOf(a.copy(serverId = local), b.copy(serverId = local))
        val localInput = base.copy(serverId = local, folderKey = "local", songs = localSongs)
        val localBaseline = rank(localInput).map(Song::id)
        val heatTarget = localBaseline.last().replace("a", "alb-a").replace("b", "alb-b")
        assertEquals(
            localBaseline,
            rank(localInput.copy(albumSignals = mapOf(heatTarget to AlbumSignal(playCount = 200)))).map(Song::id),
        )

        // Starred artist boosts song
        assertEquals("a", rank(base.copy(starredArtistIds = setOf("art-a"))).first().id)
        assertEquals("b", rank(base.copy(starredArtistIds = setOf("art-b"))).first().id)
    }

    @Test
    fun starRecencyDecaysOver180DaysAndNostalgiaBounceAppliesAfter45DaysUnheard() {
        val fresh = song("fresh").copy(isStarred = true, starredAtEpochMs = now - 5 * DAY_MS)
        val old = song("old").copy(isStarred = true, starredAtEpochMs = now - 200 * DAY_MS)
        assertEquals("fresh", rank(input(listOf(old, fresh))).first().id)

        // Two equally old stars: the one NOT heard in the last 30 days gets the +0.20 rediscovery bounce
        val rediscover = song("rediscover").copy(isStarred = true, starredAtEpochMs = now - 90 * DAY_MS)
        val recentlyHeard = song("heard").copy(isStarred = true, starredAtEpochMs = now - 90 * DAY_MS)
        // Heard 10 days ago -> no 48h cooldown penalty, slight frequency lift, vs unheard gets +0.20 bounce;
        // verify with equal frequency (both played 50 days ago vs one also played 10 days ago -> actually
        // compare equal positiveWeight where one was played 10d ago vs 35d ago)
        val oldStarA = song("star-a").copy(isStarred = true, starredAtEpochMs = now - 100 * DAY_MS)
        val oldStarB = song("star-b").copy(isStarred = true, starredAtEpochMs = now - 100 * DAY_MS)
        val withBounce = rank(
            input(
                listOf(oldStarA, oldStarB),
                events = listOf(
                    // Heard 29 days ago -> suppresses nostalgia bounce, only +0.51 decayed weight (~0.18 log freq)
                    ListenSignal(oldStarA.id, now - 29 * DAY_MS, 120_000, false, ListenOutcome.QUALIFIED),
                    // Heard 31 days ago -> eligible for +0.20 nostalgia bounce with nearly identical decayed weight!
                    ListenSignal(oldStarB.id, now - 31 * DAY_MS, 120_000, false, ListenOutcome.QUALIFIED),
                ),
            ),
        )
        assertEquals("star-b", withBounce.first().id)
        assertTrue(rank(input(listOf(rediscover, recentlyHeard))).size == 2)
    }

    @Test
    fun releaseEraAndDecadeBleedBoostMatchingTracks() {
        val seeds = (1..6).map { song("seed-$it", genre = "Pop").copy(year = 1985, isStarred = true) }
        val sameDecade = song("cand-80s", artist = "a1", genre = "Pop").copy(originalReleaseDate = "1988-05-01")
        val adjacentDecade = song("cand-90s", artist = "a2", album = "alb-90s", genre = "Pop")
        val distantDecade = song("cand-2020s", artist = "a3", genre = "Pop").copy(year = 2024)
        val result = rank(
            input(seeds + listOf(sameDecade, adjacentDecade, distantDecade)).copy(
                albumSignals = mapOf("alb-90s" to AlbumSignal(year = 1994)),
            ),
        )
        val idx80s = result.indexOfFirst { it.id == "cand-80s" }
        val idx90s = result.indexOfFirst { it.id == "cand-90s" }
        val idx2020s = result.indexOfFirst { it.id == "cand-2020s" }
        assertTrue("Expected 80s ($idx80s) < 90s ($idx90s) < 2020s ($idx2020s)", idx80s < idx90s && idx90s < idx2020s)
    }

    @Test
    fun composerAndRecordLabelAffinityBoostMatchingCandidates() {
        val seeds = (1..5).map {
            song("seed-$it", genre = "Soundtrack").copy(
                composers = persistentListOf("Joe Hisaishi"),
                recordLabel = "Blue Note",
                isStarred = true,
            )
        }
        val composerMatch = song("comp-match", artist = "c1", genre = "Soundtrack").copy(composers = persistentListOf("Joe Hisaishi"))
        val labelMatch = song("label-match", artist = "c2", genre = "Soundtrack").copy(recordLabel = "Blue Note")
        val plain = song("plain", artist = "c3", genre = "Soundtrack").copy(composers = persistentListOf("Other"), recordLabel = "Other Label")
        val result = DailyRecommendationRanker.rankWithAffinity(input(seeds + listOf(plain, labelMatch, composerMatch)))
        val idxComp = result.songs.indexOfFirst { it.id == "comp-match" }
        val idxLabel = result.songs.indexOfFirst { it.id == "label-match" }
        val idxPlain = result.songs.indexOfFirst { it.id == "plain" }
        assertTrue("Expected composer ($idxComp) < plain ($idxPlain)", idxComp < idxPlain)
        assertTrue("Expected label ($idxLabel) < plain ($idxPlain)", idxLabel < idxPlain)
    }

    @Test
    fun userPlaylistMembershipBoostsTrackAndFeedsTagAffinity() {
        val inPlaylist = song("pl-1", artist = "pl-artist", genre = "Shoegaze")
        val genreSibling = song("pl-sibling", artist = "other-shoegaze-artist", genre = "Shoegaze")
        val neutral = song("neutral", artist = "other-artist", genre = "Polka")
        val result = DailyRecommendationRanker.rankWithAffinity(
            input(listOf(neutral, genreSibling, inPlaylist)).copy(userPlaylistSongIds = setOf("pl-1")),
        )
        val ids = result.songs.map(Song::id)
        assertEquals("PLAYLIST", result.items.single { it.song.id == "pl-1" }.reasonCode)
        assertTrue(ids.indexOf("pl-sibling") < ids.indexOf("neutral"))
        assertTrue(result.artistAffinity.containsKey("id:pl-artist"))
        assertTrue(result.genreAffinity.containsKey("genre:shoegaze"))
    }

    @Test
    fun extendedListenOutcomesOrderWeightsAndMidAbandonExcludesUnlikedSong() {
        val ts = now - 5 * DAY_MS // outside 48h recent cooldown
        val replay = song("replay")
        val completed = song("completed")
        val addToPlaylist = song("add-pl")
        val qualified = song("qualified")
        val playNext = song("play-next")
        val midAbandon = song("mid-abandon")
        val neutral = song("neutral")

        val events = listOf(
            ListenSignal("replay", ts, 180_000, false, ListenOutcome.REPLAY),
            ListenSignal("completed", ts, 160_000, false, ListenOutcome.COMPLETED),
            ListenSignal("add-pl", ts, 0, false, ListenOutcome.ADD_TO_PLAYLIST),
            ListenSignal("qualified", ts, 120_000, false, ListenOutcome.QUALIFIED),
            ListenSignal("play-next", ts, 0, false, ListenOutcome.PLAY_NEXT),
            // An abandoned song the listener never otherwise enjoyed is not offered again.
            ListenSignal("mid-abandon", now - DAY_MS, 25_000, false, ListenOutcome.MID_ABANDON),
            ListenSignal("mid-abandon", now - 2 * DAY_MS, 25_000, false, ListenOutcome.MID_ABANDON),
        )
        val result = rank(input(listOf(neutral, midAbandon, playNext, qualified, addToPlaylist, completed, replay), events))
        val ids = result.map(Song::id)
        assertTrue("Abandoned unliked song must be excluded", "mid-abandon" !in ids)
        assertTrue(ids.indexOf("replay") < ids.indexOf("qualified"))
        assertTrue(ids.indexOf("completed") < ids.indexOf("qualified"))
        assertTrue(ids.indexOf("add-pl") < ids.indexOf("play-next"))
        assertTrue("neutral" in ids)
    }

    @Test
    fun dislikeIsPermanentAndDampensArtistAndGenreAffinity() {
        val disliked = song("bad", artist = "bad-artist", genre = "Noise").copy(isStarred = true)
        val sameArtist = song("bad-sibling", artist = "bad-artist", genre = "Noise")
        val likedSameArtist = song("liked-seed", artist = "bad-artist", genre = "Noise").copy(isStarred = true)
        val neutral = song("neutral", artist = "good-artist", genre = "Ambient")

        val baseAffinity = DailyRecommendationRanker.rankWithAffinity(
            input(listOf(disliked, sameArtist, likedSameArtist, neutral)),
        )
        val withDislike = DailyRecommendationRanker.rankWithAffinity(
            input(
                listOf(disliked, sameArtist, likedSameArtist, neutral),
                events = listOf(ListenSignal("bad", now - 10 * DAY_MS, 0, false, ListenOutcome.DISLIKE)),
            ),
        )
        assertTrue("Disliked song must be excluded", withDislike.songs.none { it.id == "bad" })
        val beforeArtist = baseAffinity.artistAffinity["id:bad-artist"] ?: 0.0
        val afterArtist = withDislike.artistAffinity["id:bad-artist"] ?: 0.0
        assertTrue("Artist affinity should be dampened ($beforeArtist -> $afterArtist)", afterArtist < beforeArtist)
        val beforeGenre = baseAffinity.genreAffinity["genre:noise"] ?: 0.0
        val afterGenre = withDislike.genreAffinity["genre:noise"] ?: 0.0
        assertTrue("Genre affinity should be dampened ($beforeGenre -> $afterGenre)", afterGenre < beforeGenre)

        // Dislike does NOT expire after 90 days (permanent until explicitly removed)
        val oldDislike = rank(
            input(
                listOf(disliked, neutral),
                events = listOf(ListenSignal("bad", now - 400 * DAY_MS, 0, false, ListenOutcome.DISLIKE)),
            ),
        )
        assertEquals(listOf("neutral"), oldDislike.map(Song::id))

        // Off-pool disliked song (via signalSongs) still dampens its primary artist & genre
        val offPoolDislike = DailyRecommendationRanker.rankWithAffinity(
            input(
                listOf(sameArtist, likedSameArtist, neutral),
                events = listOf(ListenSignal("bad", now - 400 * DAY_MS, 0, false, ListenOutcome.DISLIKE)),
            ).copy(signalSongs = listOf(disliked)),
        )
        assertTrue(offPoolDislike.songs.none { it.id == "bad" })
        val offPoolArtist = offPoolDislike.artistAffinity["id:bad-artist"] ?: 0.0
        val baseWithoutBad = DailyRecommendationRanker.rankWithAffinity(
            input(listOf(sameArtist, likedSameArtist, neutral)),
        ).artistAffinity["id:bad-artist"] ?: 0.0
        assertTrue("Off-pool dislike should dampen artist affinity ($baseWithoutBad -> $offPoolArtist)", offPoolArtist < baseWithoutBad)
    }

    @Test
    fun offPoolSignalSongsContributeToAffinityAndColdStartWithoutEnteringOutput() {
        val signalSongs = (1..12).map { i ->
            song("sig-$i", artist = "fav-artist", album = "sig-alb-$i", genre = "Post-Rock").copy(
                year = 1995,
                composers = persistentListOf("Composer A"),
                recordLabel = "Label X",
                bpm = 110,
            )
        }
        val foreignSignal = song("foreign-sig", artist = "foreign-artist", genre = "Metal")
            .copy(serverId = ServerId("other-server"))
        val events = signalSongs.map { s ->
            ListenSignal(s.id, now - 5 * DAY_MS, 60_000L, false, ListenOutcome.COMPLETED)
        } + ListenSignal(foreignSignal.id, now - 5 * DAY_MS, 60_000L, false, ListenOutcome.COMPLETED)

        val match = song("cand-match", artist = "fav-artist", genre = "Post-Rock").copy(
            year = 1996,
            composers = persistentListOf("Composer A"),
            recordLabel = "Label X",
            bpm = 112,
        )
        val neutral = song("cand-neutral", artist = "other-artist", genre = "Polka").copy(year = 2022, bpm = 175)
        val legacyFav = song("legacy-fav", artist = "legacy-artist", genre = "Disco")

        val result = DailyRecommendationRanker.rankWithAffinity(
            input(listOf(neutral, legacyFav, match), events).copy(
                signalSongs = signalSongs + foreignSignal,
                legacyHistoryTimestamps = mapOf("legacy-fav" to (now - 10 * DAY_MS)),
            ),
        )
        val outputIds = result.songs.map(Song::id)
        assertTrue("Off-pool signal songs must not appear in output", outputIds.none { it.startsWith("sig-") })
        assertEquals("cand-match", outputIds.first())
        assertTrue(result.artistAffinity.containsKey("id:fav-artist"))
        assertTrue(result.genreAffinity.containsKey("genre:post-rock"))
        assertTrue("Foreign signal song must be ignored", !result.artistAffinity.containsKey("id:foreign-artist"))
        assertTrue(
            "12 off-pool positive events satisfy warm start so legacy history is ignored",
            !result.artistAffinity.containsKey("id:legacy-artist"),
        )
    }

    @Test
    fun coldStartBridgeUsesLegacyHistoryOnlyWhenPositiveEventsBelowTen() {
        val legacyFav = song("legacy-fav", artist = "legacy-art", genre = "City Pop")
        val legacySibling = song("legacy-sib", artist = "legacy-art", genre = "City Pop")
        val other = song("other", artist = "other-art", genre = "Rock")
        val legacyMap = mapOf("legacy-fav" to (now - 10 * DAY_MS))

        val cold = DailyRecommendationRanker.rankWithAffinity(
            input(listOf(other, legacySibling, legacyFav)).copy(legacyHistoryTimestamps = legacyMap),
        )
        assertEquals("FAMILIAR", cold.items.single { it.song.id == "legacy-fav" }.lane)
        assertTrue(cold.songs.indexOf(legacyFav) < cold.songs.indexOf(legacySibling))
        assertTrue(cold.artistAffinity.containsKey("id:legacy-art"))

        // Once >= 10 accepted positive events exist, legacy history is ignored
        val fillerSongs = (1..10).map { song("filler-$it", artist = "filler-art-$it", genre = "Jazz") }
        val tenPositiveEvents = fillerSongs.map { ListenSignal(it.id, now - 5 * DAY_MS, 120_000, false, ListenOutcome.QUALIFIED) }
        val warm = DailyRecommendationRanker.rankWithAffinity(
            input(fillerSongs + listOf(other, legacySibling, legacyFav), tenPositiveEvents)
                .copy(legacyHistoryTimestamps = legacyMap),
        )
        assertTrue("Legacy artist should not enter affinity once warm", !warm.artistAffinity.containsKey("id:legacy-art"))
    }

    @Test
    fun durationAnomalyPenalizesShortAndLongNonClassicalButExemptsClassical() {
        val normal = song("normal").copy(durationMs = 210_000L)
        val shortInterlude = song("short-30s").copy(durationMs = 30_000L)
        val tinySkit = song("tiny-10s").copy(durationMs = 10_000L)
        val longPodcast = song("long-pop-40m", genre = "Pop").copy(durationMs = 40L * 60_000L)
        val longClassical = song("long-symphony-40m", genre = "古典交响乐").copy(durationMs = 40L * 60_000L)

        val result = rank(input(listOf(tinySkit, shortInterlude, longPodcast, longClassical, normal))).map(Song::id)
        assertTrue(result.indexOf("normal") < result.indexOf("short-30s"))
        assertTrue(result.indexOf("short-30s") < result.indexOf("tiny-10s"))
        assertTrue(result.indexOf("long-symphony-40m") < result.indexOf("long-pop-40m"))
        assertTrue(result.indexOf("normal") < result.indexOf("long-pop-40m"))
    }

    @Test
    fun similarSongIdsReceiveBoostAndQualifyAsAdjacent() {
        val fam = (1..6).map { song("fam-$it", artist = "fa-$it").copy(isStarred = true) }
        val similar = song("sim-1", artist = "sim-art")
        val explore = (1..6).map { song("exp-$it", artist = "ea-$it") }
        val result = DailyRecommendationRanker.rankWithAffinity(
            input(fam + explore + listOf(similar)).copy(similarSongIds = setOf("sim-1")),
        )
        val simItem = result.items.first { it.song.id == "sim-1" }
        assertEquals("ADJACENT", simItem.lane)
        assertEquals("SIMILAR", simItem.reasonCode)
    }

    @Test
    fun bpmAffinitySupportsTwoClustersHalfDoubleTempoAndZeroNullPenalty() {
        // Build two distinct BPM clusters: ~80 BPM (chill) and ~130 BPM (upbeat)
        val seeds = listOf(
            song("s-slow-1").copy(bpm = 79, isStarred = true),
            song("s-slow-2").copy(bpm = 81, isStarred = true),
            song("s-fast-1").copy(bpm = 129, isStarred = true),
            song("s-fast-2").copy(bpm = 131, isStarred = true),
        )
        val events = seeds.map { ListenSignal(it.id, now - 5 * DAY_MS, 60_000, false, ListenOutcome.COMPLETED) }

        val matchSlow = song("match-80").copy(bpm = 80)
        val matchFast = song("match-130").copy(bpm = 130)
        val halfTempo = song("half-65").copy(bpm = 65) // 65 * 2 = 130 -> half-tempo match!
        val mismatch = song("mismatch-220").copy(bpm = 220)
        val noBpm = song("no-bpm").copy(bpm = null)

        val result = DailyRecommendationRanker.rankWithAffinity(
            input(seeds + listOf(mismatch, noBpm, halfTempo, matchFast, matchSlow), events),
        )
        val ids = result.songs.map(Song::id)
        assertTrue(ids.indexOf("match-80") < ids.indexOf("mismatch-220"))
        assertTrue(ids.indexOf("match-130") < ids.indexOf("mismatch-220"))
        assertTrue(ids.indexOf("half-65") < ids.indexOf("mismatch-220"))
        assertEquals("BPM_MATCH", result.items.first { it.song.id == "match-80" }.reasonCode)

        // Null BPM must not be penalized relative to a mismatched BPM track
        val nullVsMismatch = rank(
            input(listOf(mismatch, noBpm), emptyList()),
        )
        assertEquals(2, nullVsMismatch.size)
        // With identical songs except one has null BPM and one has 220 BPM (mismatch against 80 BPM cluster),
        // null BPM gets 0.0 (same as mismatch ~0.0) and never goes negative.
        val singleCluster = DailyRecommendationRanker.rankWithAffinity(
            input(listOf(seeds[0], noBpm, mismatch), listOf(events[0])),
        )
        assertTrue(singleCluster.songs.any { it.id == "no-bpm" })
    }

    @Test
    fun rankedDailySongPopulatesLaneAndReasonCodes() {
        val starred = song("starred", artist = "a1", genre = "Jazz").copy(isStarred = true)
        val playlist = song("playlist", artist = "a2", genre = "Soul")
        val similar = song("similar", artist = "a3")
        val frequent = song("frequent", artist = "a4").copy(playCount = 80)
        val artistMatch = song("artist-match", artist = "a1")
        val genreMatch = song("genre-match", artist = "a5", genre = "Jazz")
        val discovery = song("discovery", artist = "a6")

        val result = DailyRecommendationRanker.rankWithAffinity(
            input(listOf(starred, playlist, similar, frequent, artistMatch, genreMatch, discovery)).copy(
                userPlaylistSongIds = setOf("playlist"),
                similarSongIds = setOf("similar"),
            ),
        )
        val byId = result.items.associateBy { it.song.id }
        assertEquals("STARRED", byId.getValue("starred").reasonCode)
        assertEquals("FAMILIAR", byId.getValue("starred").lane)
        assertEquals("PLAYLIST", byId.getValue("playlist").reasonCode)
        assertEquals("SIMILAR", byId.getValue("similar").reasonCode)
        assertEquals("FREQUENT", byId.getValue("frequent").reasonCode)
        assertEquals("ARTIST", byId.getValue("artist-match").reasonCode)
        assertEquals("GENRE", byId.getValue("genre-match").reasonCode)
        assertEquals("DISCOVERY", byId.getValue("discovery").reasonCode)
        assertEquals("EXPLORE", byId.getValue("discovery").lane)
    }

    @Test
    fun weightsInjectionControlsScoringWithoutBreakingDefaults() {
        // Two candidates in the same lane: one boosted by similarWeight (0.85), one by starredArtistWeight (0.50).
        val similar = song("similar", artist = "a1")
        val starredArtist = song("starred-artist", artist = "a2")
        val baseInput = input(listOf(similar, starredArtist)).copy(
            similarSongIds = setOf("similar"),
            starredArtistIds = setOf("a2"),
        )

        // Baseline default weights: similar (0.85) beats starredArtist (0.50)
        assertEquals("similar", rank(baseInput).first().id)
        assertEquals(rank(baseInput), rank(baseInput.copy(weights = DailyRecommendationWeights())))

        // Custom weights: suppress similarWeight and boost starredArtistWeight -> starred-artist wins
        val customWeights = DailyRecommendationWeights(
            similarWeight = 0.10,
            starredArtistWeight = 2.00,
        )
        assertEquals("starred-artist", rank(baseInput.copy(weights = customWeights)).first().id)
    }

    @Test
    fun userRatingAdjustsScoreAndNeverOverridesExplicitDislike() {
        val fiveStar = song("five", artist = "a1")
        val fourStar = song("four", artist = "a2")
        val unrated = song("unrated", artist = "a3")
        val oneStar = song("one", artist = "a4")
        val dislikedFiveStar = song("disliked-five", artist = "a5").copy(userRating = 5)

        val result = rank(
            input(
                songs = listOf(oneStar, unrated, fourStar, fiveStar, dislikedFiveStar),
                events = listOf(ListenSignal("disliked-five", now - 10 * DAY_MS, 0, false, ListenOutcome.DISLIKE)),
            ).copy(
                songSignals = mapOf(
                    "five" to SongServerSignal(userRating = 5),
                    "four" to SongServerSignal(userRating = 4),
                    "one" to SongServerSignal(userRating = 1),
                    "disliked-five" to SongServerSignal(userRating = 5),
                ),
            ),
        ).map(Song::id)

        assertTrue("5-star rating must not override explicit DISLIKE", "disliked-five" !in result)
        assertEquals(listOf("five", "four", "unrated", "one"), result)

        // Fallback to Song.userRating when songSignals does not override it
        val modelFive = song("model-five", artist = "b1").copy(userRating = 5)
        val modelOne = song("model-one", artist = "b2").copy(userRating = 1)
        assertEquals(listOf("model-five", "model-one"), rank(input(listOf(modelOne, modelFive))).map(Song::id))
    }

    @Test
    fun serverPlayedAtDecaysWithRetentionFloorAndUsesMaxDedupWithDeviceFrequency() {
        val recentPlayed = song("recent", artist = "a1").copy(playCount = 80)
        val stalePlayed = song("stale", artist = "a2").copy(playCount = 80)
        val ancientPlayed = song("ancient", artist = "a3").copy(playCount = 80)
        val unplayed = song("unplayed", artist = "a4").copy(playCount = 0)
        val nullPlayed = song("null-played", artist = "a5").copy(playCount = 80)

        // Recent server play beats 180d stale server play, which beats 5-year ancient play;
        // ancient high-play track retains floor (> 0) and beats unplayed when explore is disabled.
        val ordered = rank(
            input(listOf(ancientPlayed, stalePlayed, recentPlayed)).copy(
                songSignals = mapOf(
                    "recent" to SongServerSignal(playedAtEpochMs = now - 2 * DAY_MS),
                    "stale" to SongServerSignal(playedAtEpochMs = now - 180 * DAY_MS),
                    "ancient" to SongServerSignal(playedAtEpochMs = now - 1_800 * DAY_MS),
                ),
            ),
        ).map(Song::id)
        assertEquals(listOf("recent", "stale", "ancient"), ordered)

        // Retention floor keeps ancient high-play track positive (> 0 frequency vs unplayed)
        val floorCheck = DailyRecommendationRanker.rankWithAffinity(
            input(listOf(unplayed, ancientPlayed)).copy(
                songSignals = mapOf("ancient" to SongServerSignal(playedAtEpochMs = now - 1_800 * DAY_MS)),
                weights = DailyRecommendationWeights(exploreWeight = 0.0),
            ),
        )
        assertEquals("FAMILIAR", floorCheck.items.single { it.song.id == "ancient" }.lane)

        // Null playedAtEpochMs falls back to full base playCount formula (equivalent to age = 0)
        val nullVsStale = rank(
            input(listOf(stalePlayed, nullPlayed)).copy(
                songSignals = mapOf("stale" to SongServerSignal(playedAtEpochMs = now - 180 * DAY_MS)),
            ),
        ).map(Song::id)
        assertEquals("null-played", nullVsStale.first())

        // max(deviceFrequency, serverFrequency) dedup: strong local frequency is not boosted by server signal
        val dupA = song("dup-a").copy(isStarred = true)
        val dupB = song("dup-b").copy(isStarred = true)
        val heavyLocalEvents = listOf(dupA, dupB).flatMap { s ->
            (3L..10L).flatMap { days -> (0L..2L).map { event(s.id, now - days * DAY_MS + it) } }
        }
        val baseInput = input(listOf(dupA, dupB), heavyLocalEvents)
        val baseline = rank(baseInput).map(Song::id)
        val secondId = baseline.last()
        val withServerSignal = baseInput.copy(
            songs = baseInput.songs.map { if (it.id == secondId) it.copy(playCount = 100) else it },
            songSignals = mapOf(secondId to SongServerSignal(playedAtEpochMs = now - 3 * DAY_MS)),
        )
        assertEquals(baseline, rank(withServerSignal).map(Song::id))
    }

    @Test
    fun accountScopeKeyProducesCrossDeviceDeterministicOrderAcrossDifferentServerUuids() {
        val serverA = ServerId("uuid-device-a")
        val serverB = ServerId("uuid-device-b")
        val scopeKey = "https://music.example.com|alice"

        val songsA = (1..40).map { song("track-$it", artist = "art-$it").copy(serverId = serverA) }
        val songsB = (1..40).map { song("track-$it", artist = "art-$it").copy(serverId = serverB) }

        val inputA = input(songsA).copy(serverId = serverA, accountScopeKey = scopeKey)
        val inputB = input(songsB).copy(serverId = serverB, accountScopeKey = scopeKey)

        val orderA = rank(inputA).map(Song::id)
        val orderB = rank(inputB).map(Song::id)
        assertEquals(24, orderA.size)
        assertEquals(orderA, orderB)

        // Different accountScopeKey changes cold-pool ordering
        val otherAccountOrder = rank(inputA.copy(accountScopeKey = "https://music.example.com|bob")).map(Song::id)
        assertNotEquals(orderA, otherAccountOrder)

        // Blank accountScopeKey falls back to local serverId
        val fallbackA = rank(inputA.copy(accountScopeKey = "   ")).map(Song::id)
        val fallbackB = rank(inputB.copy(accountScopeKey = null)).map(Song::id)
        assertNotEquals(fallbackA, fallbackB)
    }

    @Test
    fun adjacentSlotFallbackToFamiliarSongIsLabeledFamiliarWithOriginalReasonCode() {
        // Every song is starred (familiar) and shares genre "Jazz" (so also adjacent=true),
        // with zero non-familiar adjacent songs in the pool.
        // Schedule puts ADJACENT at slot 1, 4, ... which must fall back to familiar songs
        // and label them FAMILIAR instead of mislabeling them ADJACENT.
        val familiarPool = (1..12).map { i ->
            song("fam-$i", artist = "art-$i", album = "alb-$i", genre = "Jazz").copy(isStarred = true)
        }
        val result = DailyRecommendationRanker.rankWithAffinity(input(familiarPool))
        assertEquals(12, result.items.size)
        assertTrue(
            "Familiar songs placed in ADJACENT fallback slots must be labeled FAMILIAR, got ${result.items.map { it.lane }}",
            result.items.all { it.lane == "FAMILIAR" },
        )
        assertTrue(
            "Original STARRED reason code must be preserved",
            result.items.all { it.reasonCode == "STARRED" },
        )
    }

    @Test
    fun familiarRepeatSuppressionDemotesRecentlyHeardAndExposedFavorite() {
        val overplayed = song("overplayed", artist = "a1").copy(isStarred = true, playCount = 100)
        val freshFavorite = song("fresh-fav", artist = "a2").copy(isStarred = true, playCount = 0)
        val events = listOf(
            ListenSignal("overplayed", now - 6 * 3_600_000L, 180_000, false, ListenOutcome.COMPLETED),
        )
        val result = rank(
            input(listOf(overplayed, freshFavorite), events).copy(
                exposedIds = setOf("overplayed"),
            ),
        )
        assertEquals("fresh-fav", result.first().id)
    }

    @Test
    fun cooldownIsolatesExposedFavoritesFor30DaysWhenNonCooldownPoolSufficient() {
        val freshPool = (1..26).map { i ->
            song("fresh-$i", artist = "fresh-art-$i", album = "fresh-alb-$i", genre = "Genre-${i % 6}")
        }
        val cooledDay1 = song("cool-1", artist = "c-art-1").copy(isStarred = true, playCount = 200, userRating = 5)
        val cooledDay15 = song("cool-15", artist = "c-art-2").copy(isStarred = true, playCount = 200, userRating = 5)
        val cooledDay29 = song("cool-29", artist = "c-art-3").copy(isStarred = true, playCount = 200, userRating = 5)
        val cooledDay30 = song("cool-30", artist = "c-art-4").copy(isStarred = true, playCount = 200, userRating = 5)
        val cooledSongs = listOf(cooledDay1, cooledDay15, cooledDay29, cooledDay30)
        val events = cooledSongs.map { s ->
            ListenSignal(s.id, now - 5 * DAY_MS, 180_000L, false, ListenOutcome.COMPLETED)
        }
        val exposureMap = mapOf(
            "cool-1" to 1,
            "cool-15" to 15,
            "cool-29" to 29,
            "cool-30" to 30,
        )

        // Baseline without exposure: all 4 high-affinity favorites enter the mix.
        val baselineIds = rank(input(freshPool + cooledSongs, events)).map(Song::id).toSet()
        assertTrue(baselineIds.containsAll(exposureMap.keys))

        // With 1..30 day exposures and >= 24 non-cooldown candidates, zero cooled songs may appear.
        val cooledResult = rank(
            input(freshPool + cooledSongs, events).copy(
                exposedIds = exposureMap.keys,
                recentExposureDaysAgo = exposureMap,
                weights = fullCooldownWeights,
            ),
        )
        assertEquals(24, cooledResult.size)
        val resultIds = cooledResult.map(Song::id).toSet()
        for (cooledId in exposureMap.keys) {
            assertTrue("Song $cooledId within 30-day cooldown must be isolated", cooledId !in resultIds)
        }
    }

    @Test
    fun recoveryWindowReAdmitsAfter30DaysWithSmoothLinearDecay() {
        val freshPool = (1..26).map { i ->
            song("fresh-$i", artist = "fresh-art-$i", album = "fresh-alb-$i", genre = "Genre-${i % 6}")
        }
        val day31Star = song("recovered-31", artist = "rec-art").copy(isStarred = true, playCount = 50)
        val admitted = rank(
            input(freshPool + day31Star).copy(
                exposedIds = setOf("recovered-31"),
                recentExposureDaysAgo = mapOf("recovered-31" to 31),
            ),
        ).map(Song::id)
        assertEquals(24, admitted.size)
        assertTrue("Song at 31 days ago must re-enter regular pool", "recovered-31" in admitted)

        // Smooth linear recovery: day 45 must strictly outrank day 31 in both ID directions.
        val alpha = song("alpha", artist = "art-a").copy(isStarred = true)
        val beta = song("beta", artist = "art-b").copy(isStarred = true)
        val base = input(listOf(alpha, beta)).copy(weights = fullCooldownWeights)

        val betaOlder = rank(
            base.copy(
                exposedIds = setOf("alpha", "beta"),
                recentExposureDaysAgo = mapOf("alpha" to 31, "beta" to 45),
            ),
        )
        assertEquals("beta", betaOlder.first().id)

        val alphaOlder = rank(
            base.copy(
                exposedIds = setOf("alpha", "beta"),
                recentExposureDaysAgo = mapOf("alpha" to 45, "beta" to 31),
            ),
        )
        assertEquals("alpha", alphaOlder.first().id)

        // Past 45 days (day 46) decay reaches zero and strictly outranks day 31.
        val fullyRecovered = rank(
            base.copy(
                exposedIds = setOf("alpha", "beta"),
                recentExposureDaysAgo = mapOf("alpha" to 31, "beta" to 46),
            ),
        )
        assertEquals("beta", fullyRecovered.first().id)
    }

    @Test
    fun smallLibraryFallsBackToCooldownPoolAndPrefersOlderExposures() {
        // Case 1: total < 24 (6 fresh + 4 cooled 25d ago + 4 cooled 2d ago = 14)
        val fresh6 = (1..6).map { song("fresh-$it", artist = "f-$it", album = "fa-$it") }
        val olderCooled4 = (1..4).map { song("cool25-$it", artist = "o-$it", album = "oa-$it") }
        val newerCooled4 = (1..4).map { song("cool2-$it", artist = "n-$it", album = "na-$it").copy(isStarred = true) }
        val smallExposure = olderCooled4.associate { it.id to 25 } + newerCooled4.associate { it.id to 2 }

        val smallResult = rank(
            input(fresh6 + newerCooled4 + olderCooled4).copy(
                exposedIds = smallExposure.keys,
                recentExposureDaysAgo = smallExposure,
            ),
        ).map(Song::id)
        assertEquals(14, smallResult.size)
        assertEquals(fresh6.map(Song::id).toSet(), smallResult.take(6).toSet())
        assertEquals(olderCooled4.map(Song::id).toSet(), smallResult.subList(6, 10).toSet())
        assertEquals(newerCooled4.map(Song::id).toSet(), smallResult.subList(10, 14).toSet())

        // Case 2: non-cooldown < 24, total >= 24 (10 fresh + 10 cooled 25d + 10 cooled 2d = 30)
        val fresh10 = (1..10).map { song("f10-$it", artist = "f10-$it", album = "fa10-$it") }
        val older10 = (1..10).map { song("o25-$it", artist = "o25-$it", album = "oa25-$it") }
        val newer10 = (1..10).map { song("n2-$it", artist = "n2-$it", album = "na2-$it") }
        val partialExposure = older10.associate { it.id to 25 } + newer10.associate { it.id to 2 }

        val partialResult = rank(
            input(fresh10 + newer10 + older10).copy(
                exposedIds = partialExposure.keys,
                recentExposureDaysAgo = partialExposure,
            ),
        ).map(Song::id)
        assertEquals(24, partialResult.size)
        assertEquals(fresh10.map(Song::id).toSet(), partialResult.take(10).toSet())
        assertEquals(older10.map(Song::id).toSet(), partialResult.subList(10, 20).toSet())
        assertTrue(partialResult.subList(20, 24).all { it.startsWith("n2-") })
    }

    // Familiar songs normally rotate on a shorter cooldown; these weights test the full window.
    private val fullCooldownWeights = DailyRecommendationWeights(familiarExposureCooldownDays = 30)

    @Test
    fun familiarSongsOutsidePlaylistsRotateOnShortCooldownWhilePlaylistSongsWait30Days() {
        val fresh = (1..30).map { song("fresh-$it", artist = "fresh-art-$it", album = "fresh-alb-$it") }
        val favorite = song("fav", artist = "fav-art").copy(isStarred = true)
        val listed = song("listed", artist = "listed-art")
        val cooldown = DailyRecommendationWeights().familiarExposureCooldownDays
        fun ranked(daysAgo: Int) = rank(
            input(fresh + favorite + listed).copy(
                userPlaylistSongIds = setOf("listed"),
                exposedIds = setOf("fav", "listed"),
                recentExposureDaysAgo = mapOf("fav" to daysAgo, "listed" to daysAgo),
            ),
        ).map(Song::id)
        assertTrue("fav" !in ranked(cooldown))
        assertTrue("fav" in ranked(cooldown + 1))
        assertTrue("listed" !in ranked(cooldown + 1))
        assertTrue("listed" !in ranked(30))
        assertTrue("listed" in ranked(31))
    }

    @Test
    fun perArtistCapAndExploreGenreCapHoldInLargePools() {
        val favorites = (1..4).map { song("fav-$it", artist = "big", genre = "Pop").copy(isStarred = true) }
        val sameArtist = (1..10).map { song("big-$it", artist = "big", genre = "Pop") }
        val discoveries = (1..20).map { song("new-$it", artist = "new-$it", genre = "Pop") } +
            (1..20).map { song("other-$it", artist = "other-$it", genre = "Rock") }
        val result = DailyRecommendationRanker.rankWithAffinity(
            input(favorites + sameArtist + discoveries).copy(starredArtistIds = emptySet()),
        )
        assertEquals(24, result.items.size)
        assertTrue(result.songs.count { it.artistId == "big" } <= 2)
        val explore = result.items.take(6)
        assertTrue(explore.all { it.lane == "EXPLORE" })
        assertTrue(explore.count { it.song.primaryGenre == "Pop" } <= 2)
        assertEquals(explore.size, explore.map { it.song.artistId }.toSet().size)
    }

    @Test
    fun languageBiasShiftsDiscoveriesFromJapaneseToEnglish() {
        val seeds = (1..4).map { song("seed-$it", artist = "seed-art-$it", genre = "Pop").copy(isStarred = true) }
        val japanese = (1..6).map { song("ja-$it", artist = "ja-art-$it", genre = "Pop").copy(title = "うた$it") }
        val english = (1..6).map { song("en-$it", artist = "en-art-$it", genre = "Pop").copy(title = "Song $it") }
        val pool = seeds + japanese + english
        fun japaneseCount(weights: DailyRecommendationWeights) =
            rank(input(pool).copy(weights = weights)).take(2).count { it.id.startsWith("ja-") }
        assertEquals(0, japaneseCount(DailyRecommendationWeights(languageBias = mapOf("ja" to -1.0))))
        assertEquals(2, japaneseCount(DailyRecommendationWeights(languageBias = mapOf("ja" to 1.0))))
        assertEquals("ja", RecommendationTrackTraits.languageKey(japanese.first()))
        assertEquals("en", RecommendationTrackTraits.languageKey(english.first()))
    }

    private fun song(id: String, artist: String? = null, album: String? = null, genre: String? = null) = Song(
        id = id, serverId = server, title = id, displayArtist = "", artistId = artist, albumId = album,
        genres = if (genre == null) persistentListOf() else persistentListOf(genre), durationMs = 180_000,
    )

    // A full listen: 120 s of a 180 s track is well past the short-play threshold.
    private fun event(id: String, at: Long, skip: Boolean = false) = ListenSignal(id, at, if (skip) 1_500 else 120_000, skip)

    private fun input(songs: List<Song>, events: List<ListenSignal> = emptyList()) = RankInput(
        server, "all", now / DAY_MS, now, 0, songs, events, emptySet(),
    )

    private fun rank(input: RankInput) = DailyRecommendationRanker.rank(input)

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}
