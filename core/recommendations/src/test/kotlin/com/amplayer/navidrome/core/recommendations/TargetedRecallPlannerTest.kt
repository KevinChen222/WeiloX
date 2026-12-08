package com.amplayer.navidrome.core.recommendations

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetedRecallPlannerTest {
    private val server = ServerId("test-server")

    @Test
    fun seedsFollowWeightedEvidenceAndDislikesSubtract() {
        val starred = song("s1", "artist-star", "Soul").copy(isStarred = true)
        val listened = (1..3).map { song("l$it", "artist-listen", "Alternative") }
        val disliked = song("d1", "artist-bad", "Noise")
        val dislikedTwin = song("d2", "artist-bad", "Noise")
        val events = listened.map { ListenSignal(it.id, 1_000L, 200_000L, false, ListenOutcome.COMPLETED) } +
            ListenSignal(disliked.id, 1_000L, 0L, false, ListenOutcome.DISLIKE) +
            ListenSignal(dislikedTwin.id, 1_000L, 200_000L, false, ListenOutcome.COMPLETED)
        val plan = TargetedRecallPlanner.plan(
            knownSongs = listOf(starred, disliked, dislikedTwin) + listened,
            starredArtistIds = listOf("artist-starred-only"),
            userPlaylistSongIds = emptySet(),
            events = events,
            legacySongIds = emptyList(),
            seedText = "seed",
        )
        val artists = plan.artists.map { it.key }
        assertEquals(listOf("artist-listen", "artist-starred-only", "artist-star"), artists)
        assertTrue("A net-negative artist is not a seed", "artist-bad" !in artists)
        assertTrue(plan.genres.none { it.key == "Noise" })
        plan.artists.forEach { seed ->
            assertEquals(TargetedRecallPlanner.ARTIST_WINDOWS, seed.windowStarts.size)
            assertTrue(seed.windowStarts.all { it >= 0.0 && it < 1.0 })
        }
    }

    @Test
    fun everyStoredSpellingOfAWinningGenreIsReadAndPlansAreDeterministic() {
        val songs = listOf(
            song("a", "x", "Pop").copy(isStarred = true),
            song("b", "y", "pop").copy(isStarred = true),
            song("c", "z", "POP").copy(isStarred = true),
        )
        fun plan(seed: String) = TargetedRecallPlanner.plan(songs, emptyList(), emptySet(), emptyList(), emptyList(), seed)
        assertEquals(setOf("Pop", "pop", "POP"), plan("d1").genres.map { it.key }.toSet())
        assertEquals(plan("d1"), plan("d1"))
        assertTrue(plan("d1").genres.first().windowStarts != plan("d2").genres.first().windowStarts)
    }

    @Test
    fun genreCatalogShareMergesSpellingsIntoRankerKeys() {
        val share = TargetedRecallPlanner.genreCatalogShare(mapOf("Pop" to 30, "pop" to 10, "J-Pop" to 12), 100)
        assertEquals(0.40, share.getValue("genre:pop"), 1e-9)
        assertEquals(0.12, share.getValue("genre:j-pop"), 1e-9)
        assertTrue(TargetedRecallPlanner.genreCatalogShare(mapOf("Pop" to 1), 0).isEmpty())
    }

    private fun song(id: String, artist: String, genre: String) = Song(
        id = id,
        serverId = server,
        title = id,
        displayArtist = artist,
        artistId = artist,
        genres = persistentListOf(genre),
        durationMs = 200_000L,
    )
}
