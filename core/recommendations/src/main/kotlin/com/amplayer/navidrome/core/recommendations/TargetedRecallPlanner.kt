package com.amplayer.navidrome.core.recommendations

import com.amplayer.navidrome.core.model.Song
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale

/**
 * Chooses targeted-recall seeds for the daily candidate pool: the listener's strongest artists
 * and genres by weighted local evidence, each read as several short windows starting at
 * day-seeded positions so that one album block cannot fill a seed's quota.
 *
 * Evidence weights: starred artist 3, starred song 2, playlist song 1.5, add-to-playlist 1.5,
 * other positive listen 1, legacy history 0.5, permanent dislike -1.5.
 */
object TargetedRecallPlanner {
    const val ARTIST_SEEDS = 16
    const val ARTIST_WINDOWS = 4
    const val ARTIST_WINDOW_SIZE = 6
    const val GENRE_SEEDS = 8
    const val GENRE_WINDOWS = 12
    const val GENRE_WINDOW_SIZE = 4

    private const val STARRED_ARTIST_WEIGHT = 3.0
    private const val STARRED_SONG_WEIGHT = 2.0
    private const val PLAYLIST_WEIGHT = 1.5
    private const val POSITIVE_WEIGHT = 1.0
    private const val LEGACY_WEIGHT = 0.5
    private const val DISLIKE_WEIGHT = -1.5
    private const val FNV_OFFSET = -3750763034362895579L
    private const val FNV_PRIME = 1_099_511_628_211L

    data class Seed(
        /** Artist id, or a raw genre name exactly as stored on songs. */
        val key: String,
        val windowStarts: List<Double>,
        val windowSize: Int,
    )

    data class Plan(
        val artists: List<Seed>,
        val genres: List<Seed>,
    ) {
        val isEmpty: Boolean get() = artists.isEmpty() && genres.isEmpty()
    }

    /**
     * [knownSongs] are the songs already loaded for the base pool and off-pool signals; evidence
     * on songs missing from it is ignored. [seedText] varies the window positions per day.
     */
    fun plan(
        knownSongs: Collection<Song>,
        starredArtistIds: Collection<String>,
        userPlaylistSongIds: Set<String>,
        events: Collection<ListenSignal>,
        legacySongIds: Collection<String>,
        seedText: String,
    ): Plan {
        val songById = HashMap<String, Song>(knownSongs.size * 2)
        knownSongs.forEach { songById.putIfAbsent(it.id, it) }
        val artistScores = HashMap<String, Double>()
        // Genre evidence is grouped case-insensitively; every stored spelling of a winning genre is read.
        val genreScores = HashMap<String, Double>()
        val genreSpellings = HashMap<String, MutableSet<String>>()

        fun credit(song: Song?, weight: Double) {
            if (song == null) return
            song.artists.map { it.id }.ifEmpty { listOfNotNull(song.artistId) }.distinct().forEach { id ->
                if (id.isNotBlank()) artistScores[id] = (artistScores[id] ?: 0.0) + weight
            }
            song.genres.filter(String::isNotBlank).distinct().forEach { raw ->
                val key = genreKey(raw)
                genreScores[key] = (genreScores[key] ?: 0.0) + weight
                genreSpellings.getOrPut(key) { sortedSetOf() } += raw
            }
        }

        starredArtistIds.filter(String::isNotBlank).distinct().forEach { id ->
            artistScores[id] = (artistScores[id] ?: 0.0) + STARRED_ARTIST_WEIGHT
        }
        songById.values.sortedBy { it.id }.forEach { song ->
            if (song.isStarred) credit(song, STARRED_SONG_WEIGHT)
            if (song.id in userPlaylistSongIds) credit(song, PLAYLIST_WEIGHT)
        }
        val disliked = events.filter { it.outcome == ListenOutcome.DISLIKE }.mapTo(HashSet()) { it.songId }
        events.sortedWith(compareBy<ListenSignal> { it.occurredAtMs }.thenBy { it.songId }).forEach { event ->
            if (event.songId in disliked) return@forEach
            when (event.outcome) {
                ListenOutcome.ADD_TO_PLAYLIST -> credit(songById[event.songId], PLAYLIST_WEIGHT)
                ListenOutcome.QUALIFIED,
                ListenOutcome.COMPLETED,
                ListenOutcome.REPLAY,
                ListenOutcome.PLAY_NEXT,
                -> credit(songById[event.songId], POSITIVE_WEIGHT)
                else -> Unit
            }
        }
        legacySongIds.sorted().forEach { credit(songById[it], LEGACY_WEIGHT) }
        disliked.sorted().forEach { credit(songById[it], DISLIKE_WEIGHT) }

        val artists = topKeys(artistScores, ARTIST_SEEDS).map { id ->
            Seed(id, windowStarts(seedText, "artist", id, ARTIST_WINDOWS), ARTIST_WINDOW_SIZE)
        }
        val genres = topKeys(genreScores, GENRE_SEEDS).flatMap { key ->
            genreSpellings[key].orEmpty().map { raw ->
                Seed(raw, windowStarts(seedText, "genre", key, GENRE_WINDOWS), GENRE_WINDOW_SIZE)
            }
        }
        return Plan(artists, genres)
    }

    /** Per-scope, per-day seed text for [plan] window positions. */
    fun seedText(serverId: String, folderKey: String, day: Long): String = "$serverId|$folderKey|$day|targeted"

    /** Ranker genre key for a raw genre name (NFKC, trimmed, lower-cased). */
    fun genreKey(raw: String): String =
        "genre:" + Normalizer.normalize(raw, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT)

    /** Catalog share per ranker genre key from raw per-name song counts. */
    fun genreCatalogShare(songsByGenreName: Map<String, Int>, totalSongs: Int): Map<String, Double> {
        if (totalSongs <= 0) return emptyMap()
        val counts = HashMap<String, Int>()
        songsByGenreName.forEach { (raw, count) ->
            if (raw.isNotBlank()) counts[genreKey(raw)] = (counts[genreKey(raw)] ?: 0) + count
        }
        return counts.mapValues { (it.value.toDouble() / totalSongs).coerceAtMost(1.0) }
    }

    private fun topKeys(scores: Map<String, Double>, limit: Int): List<String> = scores.entries
        .filter { it.value > 0.0 }
        .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
        .take(limit)
        .map { it.key }

    private fun windowStarts(seedText: String, kind: String, key: String, windows: Int): List<Double> =
        List(windows) { window ->
            (mixHash(stableHash(seedText, kind, key, window.toString())) ushr 11).toDouble() / 9_007_199_254_740_992.0
        }

    private fun stableHash(vararg parts: String): Long {
        var hash = FNV_OFFSET
        for (part in parts) {
            for (byte in part.toByteArray(StandardCharsets.UTF_8)) {
                hash = (hash xor (byte.toLong() and 0xffL)) * FNV_PRIME
            }
            hash = (hash xor 0xffL) * FNV_PRIME
        }
        return hash
    }

    private fun mixHash(value: Long): Long {
        var mixed = (value xor (value ushr 30)) * -4658895280553007687L
        mixed = (mixed xor (mixed ushr 27)) * -7723592293110705685L
        return mixed xor (mixed ushr 31)
    }
}
