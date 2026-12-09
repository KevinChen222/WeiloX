package com.amplayer.navidrome.core.recommendations

import com.amplayer.navidrome.core.model.DailyRecommendationRollover
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.abs

/** Playback or user-intent outcome feeding [DailyRecommendationRanker]. */
enum class ListenOutcome {
    QUALIFIED,
    COMPLETED,
    REPLAY,
    PLAY_NEXT,
    ADD_TO_PLAYLIST,
    MID_ABANDON,
    EARLY_SKIP,
    DISLIKE,
}

/** A bounded local playback or intent signal used by the daily ranking algorithm. */
data class ListenSignal(
    val songId: String,
    val occurredAtMs: Long,
    val heardMs: Long,
    val earlySkip: Boolean,
    val outcome: ListenOutcome = if (earlySkip) ListenOutcome.EARLY_SKIP else ListenOutcome.QUALIFIED,
) {
    init {
        require(songId.isNotBlank()) { "ListenSignal songId must not be blank" }
        require(heardMs >= 0L) { "ListenSignal heardMs must be >= 0" }
    }
}

/** Album-level context for a candidate song's parent album. */
data class AlbumSignal(
    val isStarred: Boolean = false,
    val playCount: Long = 0L,
    val year: Int? = null,
)

/**
 * Optional server-derived per-song signals decoupled from [Song] so callers can pass server play
 * timestamps and explicit ratings independently of [Song] schema evolution.
 */
data class SongServerSignal(
    val playedAtEpochMs: Long? = null,
    val userRating: Int? = null,
)

/** One ranked daily recommendation song with its assigned lane and primary reason code. */
data class RankedDailySong(
    val song: Song,
    val lane: String,
    val reasonCode: String,
)

/**
 * The complete, deterministic input to [DailyRecommendationRanker]. The caller scopes songs and
 * signals before ranking; a Song's musicFolderId alone is not proof of directory membership.
 * [day] and [zoneId] are the local calendar basis for snapshots and per-song event caps.
 * When [accountScopeKey] is non-blank, the deterministic seed uses it instead of the local
 * [serverId] UUID so devices signed into the same account agree on offline fallback order.
 */
data class RankInput(
    val serverId: ServerId,
    val folderKey: String,
    val day: Long,
    val nowMs: Long,
    val manualOrdinal: Int,
    val songs: List<Song>,
    val events: List<ListenSignal>,
    val exposedIds: Set<String> = emptySet(),
    val algorithmVersion: Int = 1,
    val zoneId: ZoneId = ZoneOffset.UTC,
    val albumSignals: Map<String, AlbumSignal> = emptyMap(),
    val starredArtistIds: Set<String> = emptySet(),
    val userPlaylistSongIds: Set<String> = emptySet(),
    val legacyHistoryTimestamps: Map<String, Long> = emptyMap(),
    val similarSongIds: Set<String> = emptySet(),
    val signalSongs: List<Song> = emptyList(),
    val songSignals: Map<String, SongServerSignal> = emptyMap(),
    val accountScopeKey: String? = null,
    val weights: DailyRecommendationWeights = DailyRecommendationWeights(),
    val recentExposureDaysAgo: Map<String, Int> = emptyMap(),
    /** Metadata of recently exposed songs, used for cross-day artist rotation. */
    val recentExposedSongs: List<Song> = emptyList(),
    /**
     * Share of the scoped catalog carrying each genre key (`genre:<case-folded name>`). Genres
     * broader than [DailyRecommendationWeights.genreSpecificityReferenceShare] contribute less
     * genre affinity; an empty map disables the adjustment.
     */
    val genreCatalogShare: Map<String, Double> = emptyMap(),
) {
    init {
        require(folderKey.isNotBlank()) { "RankInput folderKey must not be blank" }
        require(manualOrdinal >= 0) { "RankInput manualOrdinal must be >= 0" }
        require(algorithmVersion > 0) { "RankInput algorithmVersion must be > 0" }
    }
}

data class BpmAffinityPeak(
    val center: Double,
    val strength: Double,
)

data class DailyRankingResult(
    val items: List<RankedDailySong>,
    val artistAffinity: Map<String, Double>,
    val genreAffinity: Map<String, Double>,
    val decadeAffinity: Map<Int, Double> = emptyMap(),
    val composerAffinity: Map<String, Double> = emptyMap(),
    val labelAffinity: Map<String, Double> = emptyMap(),
    val bpmPeaks: List<BpmAffinityPeak> = emptyList(),
    /** Learned negative style evidence (genre or category key to penalty basis), strongest first. */
    val styleAversion: Map<String, Double> = emptyMap(),
    /** Learned negative artist evidence (artist key to penalty basis), strongest first. */
    val artistAversion: Map<String, Double> = emptyMap(),
) {
    val songs: List<Song>
        get() = items.map { it.song }
}

/** Pure JVM ranking for one already-scoped candidate pool. */
object DailyRecommendationRanker {
    private const val MAX_RESULTS = 24
    private const val DAY_MS = 86_400_000L
    private const val NINETY_DAYS_MS = 90L * DAY_MS
    private const val ONE_EIGHTY_DAYS_MS = 180L * DAY_MS
    private const val FORTY_FIVE_DAYS_MS = 45L * DAY_MS
    private const val THIRTY_DAYS_MS = 30L * DAY_MS
    private const val FORTY_EIGHT_HOURS_MS = 2L * DAY_MS
    private const val FOURTEEN_DAYS_MS = 14L * DAY_MS
    private const val SEVEN_DAYS_MS = 7L * DAY_MS

    private const val COLD_START_EVENT_THRESHOLD = 10

    private const val BPM_MIN = 20
    private const val BPM_MAX = 300
    private const val BPM_CLUSTER_SIGMA = 12.0
    private const val BPM_MIN_CLUSTER_SEPARATION = 18.0
    private const val BPM_TRANSITION_WINDOW = 15

    private val CLASSICAL_GENRE_TOKENS = listOf(
        "classical",
        "symphony",
        "concerto",
        "opera",
        "sonata",
        "古典",
        "交响",
        "协奏",
        "奏鸣",
        "室内乐",
    )

    private enum class Lane {
        FAMILIAR,
        ADJACENT,
        EXPLORE,
    }

    private enum class ConstraintLevel {
        STRICT,
        WITHOUT_GENRE,
        WITHOUT_ALBUM_AND_ARTIST,
        WITHOUT_ADJACENCY,
    }

    private data class AcceptedSignal(
        val signal: ListenSignal,
        val ageMs: Long,
        val weight: Double,
        val positive: Boolean,
        /** A QUALIFIED play cut off early; treated as weak negative style evidence, not a listen. */
        val shortPlay: Boolean = false,
    )

    private data class SignalStats(
        var positiveWeight: Double = 0.0,
        var skipWeight: Double = 0.0,
        var midAbandonWeight: Double = 0.0,
        var recentListen: Boolean = false,
        var heardInLast30Days: Boolean = false,
        var skipsInLastSevenDays: Int = 0,
        var disliked: Boolean = false,
        /** Early skips, mid abandons and short plays within the event retention window. */
        var rejections: Int = 0,
        var latestRejectionAgeMs: Long = Long.MAX_VALUE,
    ) {
        fun recordRejection(ageMs: Long) {
            rejections += 1
            if (ageMs < latestRejectionAgeMs) latestRejectionAgeMs = ageMs
        }
    }

    private data class BpmPeak(
        val center: Double,
        val strength: Double,
    )

    private data class Affinity(
        val artists: Map<String, Double>,
        val genres: Map<String, Double>,
        val decades: Map<Int, Double>,
        val composers: Map<String, Double>,
        val labels: Map<String, Double>,
        val bpmPeaks: List<BpmPeak>,
        val unabsorbedArtistDislike: Map<String, Double>,
        val unabsorbedGenreDislike: Map<String, Double>,
        val currentDecade: Int,
    )

    private data class Candidate(
        val song: Song,
        val trackTitle: String,
        val releaseVersion: String,
        val originalReleaseDate: String,
        val cueSlice: LocalCuePlaybackPath?,
        val positiveWeight: Double,
        val familiar: Boolean,
        val adjacent: Boolean,
        val score: Double,
        val tieBreak: Long,
        val primaryArtist: String?,
        val genreKeys: Set<String>,
        val albumKey: String?,
        val reasonCode: String,
        val inCooldown: Boolean,
        /** Shares style (genre, category, or artist) with the listener's positive profile. */
        val styleMatch: Boolean,
        /** No positive artist affinity, no starred artist and not server-similar: a new-artist discovery. */
        val newArtist: Boolean,
    )

    private data class SelectedSlot(
        val candidate: Candidate,
        val lane: Lane,
    )

    private class SelectionState(
        val slots: Array<SelectedSlot?> = arrayOfNulls(MAX_RESULTS),
        val selectedIds: MutableSet<String> = mutableSetOf(),
        val artistCounts: MutableMap<String, Int> = mutableMapOf(),
        val albumCounts: MutableMap<String, Int> = mutableMapOf(),
        val genreCounts: MutableMap<String, Int> = mutableMapOf(),
    )

    fun rank(input: RankInput): List<Song> = rankWithAffinity(input).songs

    fun rankWithAffinity(input: RankInput): DailyRankingResult {
        val scopedSongs = input.songs
            .asSequence()
            .filter { it.serverId == input.serverId }
            .groupBy { it.id }
            .values
            .map { songs -> songs.reduce(::betterSong) }
            .sortedBy { it.id }
            .toList()
        if (scopedSongs.isEmpty()) return DailyRankingResult(emptyList(), emptyMap(), emptyMap())

        val songById = scopedSongs.associateBy { it.id }
        val knownSongsById = LinkedHashMap<String, Song>(songById.size + input.signalSongs.size)
        input.signalSongs
            .asSequence()
            .filter { it.serverId == input.serverId }
            .groupBy { it.id }
            .values
            .map { songs -> songs.reduce(::betterSong) }
            .sortedBy { it.id }
            .forEach { song -> knownSongsById[song.id] = song }
        for (song in scopedSongs) {
            val existing = knownSongsById[song.id]
            knownSongsById[song.id] = if (existing == null) song else betterSong(song, existing)
        }
        val acceptedSignals = collectAcceptedSignals(input, knownSongsById)
        val positiveEventCount = acceptedSignals.count { it.positive }
        val legacyWeights = if (positiveEventCount < COLD_START_EVENT_THRESHOLD) {
            collectLegacyHistoryWeights(input, knownSongsById)
        } else {
            emptyMap()
        }
        val signalStats = buildSignalStats(acceptedSignals, legacyWeights)
        val affinity = buildAffinity(scopedSongs, acceptedSignals, legacyWeights, signalStats, knownSongsById, input)
        val seedScope = input.accountScopeKey?.takeUnless(String::isBlank) ?: input.serverId.value
        val seed = stableHash(
            seedScope,
            input.folderKey,
            input.day.toString(),
            input.algorithmVersion.toString(),
            input.manualOrdinal.toString(),
        )
        val artistExposureCounts = HashMap<String, Int>()
        for (song in input.recentExposedSongs.distinctBy { it.id }) {
            val daysAgo = effectiveExposureDaysAgo(song.id, input) ?: continue
            if (daysAgo > input.weights.artistFatigueWindowDays) continue
            artistKeys(song).firstOrNull()?.let { artistExposureCounts[it] = (artistExposureCounts[it] ?: 0) + 1 }
        }

        val candidates = scopedSongs
            .filter { song ->
                val stats = signalStats[song.id]
                (stats?.skipsInLastSevenDays ?: 0) < 2 && stats?.disliked != true &&
                    !isRejectedDiscovery(song, stats, input) &&
                    !isBlockedPlaylistRepeat(song, input) &&
                    !isUnwantedVersion(song, stats, input)
            }
            .map { song -> candidateFor(song, signalStats[song.id], affinity, input, seed, artistExposureCounts) }
            .let(::deduplicateRecordings)
            .sortedWith(candidateOrder)

        val selected = select(candidates, input.weights)
        return DailyRankingResult(
            items = selected.map { slot ->
                RankedDailySong(
                    song = slot.candidate.song,
                    lane = slot.lane.name,
                    reasonCode = slot.candidate.reasonCode,
                )
            },
            artistAffinity = affinity.artists.topWeights(64),
            genreAffinity = affinity.genres.topWeights(32),
            decadeAffinity = affinity.decades.entries
                .asSequence()
                .filter { it.value > 0.0 }
                .sortedWith(compareByDescending<Map.Entry<Int, Double>> { it.value }.thenBy { it.key })
                .take(16)
                .associate { it.key to it.value },
            composerAffinity = affinity.composers.topWeights(32),
            labelAffinity = affinity.labels.topWeights(32),
            bpmPeaks = affinity.bpmPeaks.map { BpmAffinityPeak(center = it.center, strength = it.strength) },
            styleAversion = affinity.unabsorbedGenreDislike.topWeights(16),
            artistAversion = affinity.unabsorbedArtistDislike.topWeights(16),
        )
    }

    // A song the listener cut off and never otherwise enjoyed is not offered again while the
    // rejection is within the event retention window. A liked song that was cut off is treated
    // as overplayed and rests for the fatigue cooldown instead.
    private fun isRejectedDiscovery(song: Song, stats: SignalStats?, input: RankInput): Boolean {
        if (stats == null || stats.rejections == 0) return false
        val liked = stats.positiveWeight > 0.0 || song.isStarred || song.id in input.userPlaylistSongIds
        if (!liked) return true
        return stats.latestRejectionAgeMs <= input.weights.fatigueSkipCooldownDays * DAY_MS
    }

    private fun isBlockedPlaylistRepeat(song: Song, input: RankInput): Boolean {
        if (song.id !in input.userPlaylistSongIds) return false
        val daysAgo = effectiveExposureDaysAgo(song.id, input) ?: return false
        return daysAgo <= input.weights.playlistRepeatCooldownDays
    }

    // Remix, live, instrumental and spoken versions are only kept when the listener chose them.
    private fun isUnwantedVersion(song: Song, stats: SignalStats?, input: RankInput): Boolean {
        if (song.isStarred || song.id in input.userPlaylistSongIds || (stats?.positiveWeight ?: 0.0) > 0.0) return false
        return RecommendationTrackTraits.isVersionVariant(song)
    }

    private fun Map<String, Double>.topWeights(limit: Int): Map<String, Double> = entries
        .asSequence()
        .filter { it.value > 0.0 }
        .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
        .take(limit)
        .associate { it.key to it.value }

    private fun collectAcceptedSignals(
        input: RankInput,
        songs: Map<String, Song>,
    ): List<AcceptedSignal> {
        val accepted = mutableListOf<AcceptedSignal>()
        val perSongDayBucketCount = mutableMapOf<Triple<String, Long, Int>, Int>()
        val ordered = input.events.sortedWith(
            compareByDescending<ListenSignal> { it.occurredAtMs }
                .thenByDescending { outcomePriority(it.outcome) }
                .thenByDescending { it.heardMs }
                .thenBy { it.songId }
                .thenBy { it.earlySkip },
        )

        for (signal in ordered) {
            if (signal.songId !in songs) continue
            val ageMs = ageMs(input.nowMs, signal.occurredAtMs) ?: continue
            val outcome = signal.outcome
            if (outcome == ListenOutcome.DISLIKE) {
                accepted += AcceptedSignal(
                    signal = signal,
                    ageMs = ageMs,
                    weight = 1.0,
                    positive = false,
                )
                continue
            }
            if (ageMs > NINETY_DAYS_MS) continue
            val isShortPlay = outcome == ListenOutcome.QUALIFIED && isShortPlay(signal, songs[signal.songId], input.weights)

            when (outcome) {
                ListenOutcome.QUALIFIED,
                ListenOutcome.COMPLETED,
                ListenOutcome.REPLAY,
                -> if (signal.heardMs <= 0L) continue
                ListenOutcome.PLAY_NEXT,
                ListenOutcome.ADD_TO_PLAYLIST,
                ListenOutcome.MID_ABANDON,
                ListenOutcome.EARLY_SKIP,
                ListenOutcome.DISLIKE,
                -> Unit
            }

            val positive = isPositiveOutcome(outcome) && !isShortPlay
            val bucketKind = if (positive) 1 else 0
            val limit = if (positive) 3 else 2
            val bucket = Triple(
                signal.songId,
                DailyRecommendationRollover.epochDay(signal.occurredAtMs, input.zoneId),
                bucketKind,
            )
            val used = perSongDayBucketCount[bucket] ?: 0
            if (used >= limit) continue
            perSongDayBucketCount[bucket] = used + 1

            val weights = input.weights
            val positiveHalfLifeMs = weights.positiveEventHalfLifeDays * DAY_MS
            if (isShortPlay) {
                accepted += AcceptedSignal(
                    signal = signal,
                    ageMs = ageMs,
                    weight = weights.shortPlayStyleWeight * decay(ageMs, positiveHalfLifeMs),
                    positive = false,
                    shortPlay = true,
                )
                continue
            }
            val (baseWeight, halfLifeMs) = when (outcome) {
                ListenOutcome.REPLAY -> weights.replayEventWeight to positiveHalfLifeMs
                ListenOutcome.COMPLETED -> weights.completedEventWeight to positiveHalfLifeMs
                ListenOutcome.ADD_TO_PLAYLIST -> weights.addToPlaylistEventWeight to (weights.addToPlaylistHalfLifeDays * DAY_MS)
                ListenOutcome.QUALIFIED -> weights.qualifiedEventWeight to positiveHalfLifeMs
                ListenOutcome.PLAY_NEXT -> weights.playNextEventWeight to positiveHalfLifeMs
                ListenOutcome.EARLY_SKIP -> weights.earlySkipEventWeight to (weights.earlySkipHalfLifeDays * DAY_MS)
                ListenOutcome.MID_ABANDON -> weights.midAbandonEventWeight to (weights.midAbandonHalfLifeDays * DAY_MS)
                ListenOutcome.DISLIKE -> 1.00 to NINETY_DAYS_MS.toDouble()
            }
            accepted += AcceptedSignal(
                signal = signal,
                ageMs = ageMs,
                weight = baseWeight * decay(ageMs, halfLifeMs),
                positive = positive,
            )
        }
        return accepted
    }

    private fun isShortPlay(signal: ListenSignal, song: Song?, weights: DailyRecommendationWeights): Boolean {
        if (signal.heardMs >= weights.shortPlayMaxHeardMs) return false
        val durationMs = song?.durationMs ?: 0L
        return durationMs <= 0L || signal.heardMs < durationMs * weights.shortPlayMaxFraction
    }

    private fun collectLegacyHistoryWeights(
        input: RankInput,
        songs: Map<String, Song>,
    ): Map<String, Double> {
        if (input.legacyHistoryTimestamps.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, Double>()
        for (songId in input.legacyHistoryTimestamps.keys.sorted()) {
            if (songId !in songs) continue
            val ts = input.legacyHistoryTimestamps[songId] ?: continue
            val ageMs = ageMs(input.nowMs, ts) ?: continue
            if (ageMs > ONE_EIGHTY_DAYS_MS) continue
            val weight = input.weights.legacyHistoryWeight * decay(ageMs, input.weights.legacyHistoryHalfLifeDays * DAY_MS)
            if (weight > 0.0) result[songId] = weight
        }
        return result
    }

    private fun buildSignalStats(
        acceptedSignals: List<AcceptedSignal>,
        legacyWeights: Map<String, Double>,
    ): Map<String, SignalStats> {
        val stats = mutableMapOf<String, SignalStats>()
        for (accepted in acceptedSignals) {
            val songStats = stats.getOrPut(accepted.signal.songId) { SignalStats() }
            if (accepted.shortPlay) {
                songStats.recordRejection(accepted.ageMs)
                if (accepted.ageMs <= FOURTEEN_DAYS_MS) songStats.midAbandonWeight += accepted.weight
                continue
            }
            when (accepted.signal.outcome) {
                ListenOutcome.DISLIKE -> {
                    songStats.disliked = true
                }
                ListenOutcome.QUALIFIED,
                ListenOutcome.COMPLETED,
                ListenOutcome.REPLAY,
                -> {
                    songStats.positiveWeight += accepted.weight
                    if (accepted.ageMs <= FORTY_EIGHT_HOURS_MS) songStats.recentListen = true
                    if (accepted.ageMs <= THIRTY_DAYS_MS) songStats.heardInLast30Days = true
                }
                ListenOutcome.PLAY_NEXT,
                ListenOutcome.ADD_TO_PLAYLIST,
                -> {
                    songStats.positiveWeight += accepted.weight
                }
                ListenOutcome.EARLY_SKIP -> {
                    songStats.recordRejection(accepted.ageMs)
                    if (accepted.ageMs <= FOURTEEN_DAYS_MS) songStats.skipWeight += accepted.weight
                    if (accepted.ageMs <= SEVEN_DAYS_MS) songStats.skipsInLastSevenDays += 1
                }
                ListenOutcome.MID_ABANDON -> {
                    songStats.recordRejection(accepted.ageMs)
                    if (accepted.ageMs <= FOURTEEN_DAYS_MS) songStats.midAbandonWeight += accepted.weight
                }
            }
        }
        for ((songId, weight) in legacyWeights) {
            val songStats = stats.getOrPut(songId) { SignalStats() }
            songStats.positiveWeight += weight
        }
        return stats
    }

    private fun buildAffinity(
        songs: List<Song>,
        acceptedSignals: List<AcceptedSignal>,
        legacyWeights: Map<String, Double>,
        signalStats: Map<String, SignalStats>,
        songById: Map<String, Song>,
        input: RankInput,
    ): Affinity {
        val artistWeights = mutableMapOf<String, Double>()
        val genreWeights = mutableMapOf<String, Double>()
        val artistNegative = mutableMapOf<String, Double>()
        val genreNegative = mutableMapOf<String, Double>()
        val decadeWeights = mutableMapOf<Int, Double>()
        val composerWeights = mutableMapOf<String, Double>()
        val labelWeights = mutableMapOf<String, Double>()
        val bpmWeights = mutableMapOf<Int, Double>()
        val currentDecade = Instant.ofEpochMilli(input.nowMs).atZone(input.zoneId).year / 10 * 10

        fun addSongTags(song: Song, weight: Double) {
            if (weight <= 0.0) return
            val artists = artistKeys(song)
            val genres = styleKeys(song, input)
            val composers = composerKeys(song)
            val label = labelKey(song)
            val decade = resolveDecade(song, song.albumId?.let(input.albumSignals::get))
            val bpm = song.bpm?.takeIf { it in BPM_MIN..BPM_MAX }

            if (artists.isNotEmpty()) {
                val share = weight / artists.size
                artists.forEach { artistWeights[it] = (artistWeights[it] ?: 0.0) + share }
            }
            if (genres.isNotEmpty()) {
                val share = weight / genres.size
                genres.forEach { genreWeights[it] = (genreWeights[it] ?: 0.0) + share }
            }
            if (decade != null) {
                decadeWeights[decade] = (decadeWeights[decade] ?: 0.0) + weight
                val bleed = weight * input.weights.decadeBleedFactor
                decadeWeights[decade - 10] = (decadeWeights[decade - 10] ?: 0.0) + bleed
                if (decade + 10 <= currentDecade) {
                    decadeWeights[decade + 10] = (decadeWeights[decade + 10] ?: 0.0) + bleed
                }
            }
            if (composers.isNotEmpty()) {
                val share = weight / composers.size
                composers.forEach { composerWeights[it] = (composerWeights[it] ?: 0.0) + share }
            }
            if (label != null) {
                labelWeights[label] = (labelWeights[label] ?: 0.0) + weight
            }
            if (bpm != null) {
                bpmWeights[bpm] = (bpmWeights[bpm] ?: 0.0) + weight
            }
        }

        // Negative evidence lands on the primary artist and is shared across style keys.
        fun addNegativeTags(song: Song, weight: Double) {
            if (weight <= 0.0) return
            artistKeys(song).firstOrNull()?.let { primary ->
                artistNegative[primary] = (artistNegative[primary] ?: 0.0) + weight
            }
            val genres = styleKeys(song, input)
            if (genres.isNotEmpty()) {
                val share = weight / genres.size
                genres.forEach { genreNegative[it] = (genreNegative[it] ?: 0.0) + share }
            }
        }

        val weights = input.weights
        for (song in songs) {
            if (signalStats[song.id]?.disliked == true) continue
            if (song.isStarred) addSongTags(song, weights.starredTagWeight)
            if (song.id in input.userPlaylistSongIds) addSongTags(song, weights.playlistTagWeight)
        }
        acceptedSignals
            .asSequence()
            .filter { it.positive }
            .forEach { accepted ->
                if (signalStats[accepted.signal.songId]?.disliked != true) {
                    songById[accepted.signal.songId]?.let { addSongTags(it, accepted.weight) }
                }
            }
        for ((songId, weight) in legacyWeights) {
            if (signalStats[songId]?.disliked != true) {
                songById[songId]?.let { addSongTags(it, weight) }
            }
        }

        for (song in songById.values) {
            if (signalStats[song.id]?.disliked == true) addNegativeTags(song, weights.dislikeAffinityPenalty)
        }
        // Skips on songs the listener otherwise likes are fatigue, not a style judgement.
        val positiveHalfLifeMs = weights.positiveEventHalfLifeDays * DAY_MS
        for (accepted in acceptedSignals) {
            val styleWeight = when {
                accepted.shortPlay -> weights.shortPlayStyleWeight
                accepted.signal.outcome == ListenOutcome.EARLY_SKIP -> weights.earlySkipStyleWeight
                accepted.signal.outcome == ListenOutcome.MID_ABANDON -> weights.midAbandonStyleWeight
                else -> continue
            }
            val song = songById[accepted.signal.songId] ?: continue
            val stats = signalStats[song.id]
            if (stats?.disliked == true || (stats?.positiveWeight ?: 0.0) > 0.0) continue
            if (song.isStarred || song.id in input.userPlaylistSongIds) continue
            addNegativeTags(song, styleWeight * decay(accepted.ageMs, positiveHalfLifeMs))
        }

        fun resolveNet(
            positive: Map<String, Double>,
            negative: Map<String, Double>,
        ): Pair<Map<String, Double>, Map<String, Double>> {
            val affinity = mutableMapOf<String, Double>()
            val unabsorbed = mutableMapOf<String, Double>()
            for (key in (positive.keys + negative.keys).sorted()) {
                val net = (positive[key] ?: 0.0) - (negative[key] ?: 0.0)
                // Style categories only carry aversion: positives offset learned dislike but never
                // make an untagged, classical or soundtrack track look like a style match.
                if (net > 0.0 && !key.startsWith(CATEGORY_KEY_PREFIX)) {
                    affinity[key] = affinityValue(net, weights.affinitySaturationK)
                } else if (net < 0.0) {
                    unabsorbed[key] = affinityValue(-net, weights.affinitySaturationK).coerceAtMost(weights.unabsorbedDislikeCap)
                }
            }
            return affinity to unabsorbed
        }

        val (finalArtists, unabsorbedArtistDislike) = resolveNet(artistWeights, artistNegative)
        val (finalGenres, unabsorbedGenreDislike) = resolveNet(genreWeights, genreNegative)

        return Affinity(
            artists = finalArtists,
            genres = finalGenres,
            decades = decadeWeights.mapValues { affinityValue(it.value, weights.affinitySaturationK) },
            composers = composerWeights.mapValues { affinityValue(it.value, weights.affinitySaturationK) },
            labels = labelWeights.mapValues { affinityValue(it.value, weights.affinitySaturationK) },
            bpmPeaks = buildBpmPeaks(bpmWeights, weights.bpmPeakSaturationK),
            unabsorbedArtistDislike = unabsorbedArtistDislike,
            unabsorbedGenreDislike = unabsorbedGenreDislike,
            currentDecade = currentDecade,
        )
    }

    private fun styleKeys(song: Song, input: RankInput): Set<String> {
        val genres = genreKeys(song)
        val categories = RecommendationTrackTraits.categoryKeys(song, resolveDecade(song, song.albumId?.let(input.albumSignals::get)))
        return if (categories.isEmpty()) genres else genres + categories
    }

    private fun buildBpmPeaks(bpmWeights: Map<Int, Double>, saturationK: Double): List<BpmPeak> {
        if (bpmWeights.isEmpty()) return emptyList()
        val sortedBpms = bpmWeights.keys.sorted()

        fun smoothedWeight(center: Int): Double {
            var total = 0.0
            for (bpm in sortedBpms) {
                val w = bpmWeights[bpm] ?: continue
                val diff = (bpm - center) / BPM_CLUSTER_SIGMA
                total += w * StrictMath.exp(-0.5 * diff * diff)
            }
            return total
        }

        fun peakAt(center: Int): BpmPeak {
            var weightedBpm = 0.0
            var totalWeight = 0.0
            for (bpm in sortedBpms) {
                if (abs(bpm - center) <= BPM_CLUSTER_SIGMA) {
                    val w = bpmWeights[bpm] ?: continue
                    weightedBpm += bpm * w
                    totalWeight += w
                }
            }
            val centroid = if (totalWeight > 0.0) weightedBpm / totalWeight else center.toDouble()
            val strength = totalWeight / (totalWeight + saturationK)
            return BpmPeak(center = centroid, strength = strength)
        }

        val firstCenter = sortedBpms.maxWith(
            compareBy<Int> { smoothedWeight(it) }.thenByDescending { -it },
        )
        val firstPeak = peakAt(firstCenter)

        val secondCandidates = sortedBpms.filter { abs(it - firstPeak.center) >= BPM_MIN_CLUSTER_SEPARATION }
        if (secondCandidates.isEmpty()) return listOf(firstPeak)

        val secondCenter = secondCandidates.maxWith(
            compareBy<Int> { smoothedWeight(it) }.thenByDescending { -it },
        )
        val secondPeak = peakAt(secondCenter)
        return if (secondPeak.strength > 0.0) listOf(firstPeak, secondPeak) else listOf(firstPeak)
    }

    private fun scoreBpm(bpm: Int?, peaks: List<BpmPeak>): Double {
        val valid = bpm?.takeIf { it in BPM_MIN..BPM_MAX } ?: return 0.0
        if (peaks.isEmpty()) return 0.0
        var best = 0.0
        for (peak in peaks) {
            val direct = gaussian(valid.toDouble(), peak.center, BPM_CLUSTER_SIGMA)
            val half = 0.5 * gaussian(valid * 2.0, peak.center, BPM_CLUSTER_SIGMA)
            val dbl = 0.5 * gaussian(valid * 0.5, peak.center, BPM_CLUSTER_SIGMA)
            val match = maxOf(direct, half, dbl) * peak.strength
            if (match > best) best = match
        }
        return best.coerceIn(0.0, 1.0)
    }

    private fun gaussian(value: Double, center: Double, sigma: Double): Double {
        val z = (value - center) / sigma
        return StrictMath.exp(-0.5 * z * z)
    }

    private fun candidateFor(
        song: Song,
        stats: SignalStats?,
        affinity: Affinity,
        input: RankInput,
        seed: Long,
        artistExposureCounts: Map<String, Int>,
    ): Candidate {
        val weights = input.weights
        val actualStats = stats ?: SignalStats()
        val artists = artistKeys(song)
        val genres = styleKeys(song, input)
        val primaryArtist = artists.firstOrNull()
        val albumSignal = song.albumId?.let(input.albumSignals::get)
        val songSignal = input.songSignals[song.id]

        val artistScore = artists.maxOfOrNull { affinity.artists[it] ?: 0.0 } ?: 0.0
        val genreScore = genres.maxOfOrNull { (affinity.genres[it] ?: 0.0) * genreSpecificity(it, input) } ?: 0.0
        val decade = resolveDecade(song, albumSignal)
        val eraScore = decade?.let { affinity.decades[it] ?: 0.0 } ?: 0.0
        val composerScore = composerKeys(song).maxOfOrNull { affinity.composers[it] ?: 0.0 } ?: 0.0
        val labelScore = labelKey(song)?.let { affinity.labels[it] ?: 0.0 } ?: 0.0
        val bpmScore = scoreBpm(song.bpm, affinity.bpmPeaks)

        val deviceFrequency = normalizeLog(actualStats.positiveWeight, weights.deviceFrequencyLogCap)
        val serverFrequency = computeServerFrequency(song, songSignal?.playedAtEpochMs, input)
        val frequency = maxOf(deviceFrequency, serverFrequency)

        val ageMs = song.createdAtEpochMs?.let { ageMs(input.nowMs, it) }
        val freshness = ageMs?.let { decay(it, weights.freshnessHalfLifeDays * DAY_MS) } ?: 0.0

        val (starFactor, nostalgiaBounce) = computeStarFactorAndBounce(song, actualStats, input.nowMs, weights)
        val albumStarBoost = if (albumSignal?.isStarred == true) {
            if (song.isStarred) weights.albumStarWhenSongStarredWeight else weights.albumStarWhenSongUnstarredWeight
        } else {
            0.0
        }
        val albumHeatBoost = if (!input.serverId.isLocalFolderId && albumSignal != null && albumSignal.playCount > 0L) {
            weights.albumHeatWeight * normalizeLog(albumSignal.playCount.toDouble(), weights.albumHeatLogCap)
        } else {
            0.0
        }
        val hasStarredArtist = hasStarredArtist(song, input.starredArtistIds)
        val starredArtistBoost = if (hasStarredArtist) weights.starredArtistWeight else 0.0
        val inUserPlaylist = song.id in input.userPlaylistSongIds
        val playlistBoost = if (inUserPlaylist) weights.playlistWeight else 0.0
        val isSimilar = song.id in input.similarSongIds
        val similarBoost = if (isSimilar) weights.similarWeight else 0.0
        val effectiveUserRating = songSignal?.userRating ?: song.userRating
        val ratingAdjustment = when (effectiveUserRating) {
            5 -> weights.fiveStarRatingBoost
            4 -> weights.fourStarRatingBoost
            1 -> -weights.oneStarRatingPenalty
            else -> 0.0
        }

        val familiar = song.isStarred || frequency > 0.0 || inUserPlaylist
        val exposureDaysAgo = effectiveExposureDaysAgo(song.id, input)
        // Familiar non-playlist songs rotate on a shorter cooldown so the familiar lane keeps its
        // quota over long runs; playlist songs and new songs keep the full cooldown.
        val cooldownDays = if (familiar && !inUserPlaylist) {
            minOf(weights.familiarExposureCooldownDays, weights.exposureCooldownDays)
        } else {
            weights.exposureCooldownDays
        }
        val inCooldown = exposureDaysAgo != null && exposureDaysAgo in 1..cooldownDays
        val exposurePenalty = computeExposurePenalty(exposureDaysAgo, cooldownDays, weights)
        val explore = when {
            frequency > 0.0 -> 0.0
            !inCooldown -> 1.0
            else -> weights.exploreExposedFactor
        }
        val artistFatigue = if (primaryArtist == null) {
            0.0
        } else {
            val count = artistExposureCounts[primaryArtist] ?: 0
            weights.artistFatigueWeight * (count.toDouble() / weights.artistFatigueSaturation).coerceAtMost(1.0)
        }

        val tieBreak = mixHash(stableHash(seed.toString(), song.id))
        val languageBias = if (familiar || weights.languageBias.isEmpty()) {
            0.0
        } else {
            RecommendationTrackTraits.languageKey(song)?.let { weights.languageBias[it] } ?: 0.0
        }
        val skipPenalty = ((actualStats.skipWeight + actualStats.midAbandonWeight) / 2.0).coerceAtMost(1.0)
        val recentListen = if (actualStats.recentListen) 1.0 else 0.0
        val effectiveRecentListenPenalty = if (familiar) {
            weights.recentListenPenalty + weights.familiarRecentListenExtraPenalty
        } else {
            weights.recentListenPenalty
        }
        val durationPenalty = durationAnomalyPenalty(song, weights)
        val residualDislikePenalty = computeResidualDislikePenalty(primaryArtist, genres, affinity, weights)

        val score = weights.starWeight * starFactor + nostalgiaBounce +
            weights.frequencyWeight * frequency +
            weights.artistWeight * artistScore +
            weights.genreWeight * genreScore +
            weights.freshnessWeight * freshness +
            weights.exploreWeight * explore +
            albumStarBoost +
            albumHeatBoost +
            starredArtistBoost +
            weights.eraWeight * eraScore +
            weights.composerWeight * composerScore +
            weights.labelWeight * labelScore +
            playlistBoost +
            similarBoost +
            weights.bpmWeight * bpmScore +
            ratingAdjustment +
            languageBias -
            weights.skipPenaltyWeight * skipPenalty -
            effectiveRecentListenPenalty * recentListen -
            exposurePenalty -
            artistFatigue -
            durationPenalty -
            residualDislikePenalty +
            weights.tieBreakWeight * unitHash(tieBreak)

        val reasonCode = resolveReasonCode(
            song = song,
            inUserPlaylist = inUserPlaylist,
            isSimilar = isSimilar,
            frequency = frequency,
            frequencyWeight = weights.frequencyWeight,
            artistContribution = weights.artistWeight * artistScore + starredArtistBoost,
            genreContribution = weights.genreWeight * genreScore,
            bpmContribution = weights.bpmWeight * bpmScore,
            composerLabelContribution = weights.composerWeight * composerScore + weights.labelWeight * labelScore,
            eraContribution = weights.eraWeight * eraScore,
            albumStarContribution = albumStarBoost,
        )

        return Candidate(
            song = song,
            trackTitle = normalized(song.title),
            releaseVersion = normalized(song.releaseVersion.orEmpty()),
            originalReleaseDate = normalized(song.originalReleaseDate.orEmpty()),
            cueSlice = LocalCuePlaybackPath.decode(song.path),
            positiveWeight = actualStats.positiveWeight,
            familiar = familiar,
            adjacent = artistScore > 0.0 ||
                genreScore > 0.0 ||
                isSimilar ||
                hasStarredArtist ||
                albumSignal?.isStarred == true ||
                composerScore > 0.0 ||
                labelScore > 0.0 ||
                eraScore > 0.0 ||
                bpmScore > 0.0,
            score = score,
            tieBreak = tieBreak,
            primaryArtist = primaryArtist,
            // Diversity caps count real genre tags only; style categories affect scoring alone.
            genreKeys = genreKeys(song),
            albumKey = albumKey(song, primaryArtist),
            reasonCode = reasonCode,
            inCooldown = inCooldown,
            styleMatch = genreScore > 0.0 || artistScore > 0.0 || hasStarredArtist || isSimilar,
            newArtist = artistScore <= 0.0 && !hasStarredArtist && !isSimilar,
        )
    }

    private fun effectiveExposureDaysAgo(songId: String, input: RankInput): Int? {
        val explicit = input.recentExposureDaysAgo[songId]
        if (explicit != null) return explicit.takeIf { it > 0 }
        return if (songId in input.exposedIds) 1 else null
    }

    private fun computeExposurePenalty(daysAgo: Int?, cooldownDays: Int, weights: DailyRecommendationWeights): Double {
        if (daysAgo == null || daysAgo <= 0) return 0.0
        if (daysAgo <= cooldownDays) {
            return weights.exposureCooldownPenalty * (1.0 - daysAgo.toDouble() / (cooldownDays + 1.0))
        }
        val recoveryDays = weights.exposureRecoveryDays
        val recoveryEnd = cooldownDays + recoveryDays
        if (daysAgo <= recoveryEnd) {
            return weights.exposureRecoveryPenalty * (1.0 - (daysAgo - cooldownDays).toDouble() / (recoveryDays + 1.0))
        }
        return 0.0
    }

    private fun computeServerFrequency(
        song: Song,
        playedAtEpochMs: Long?,
        input: RankInput,
    ): Double {
        if (input.serverId.isLocalFolderId || song.playCount <= 0L) return 0.0
        val weights = input.weights
        val base = normalizeLog(song.playCount.toDouble(), weights.serverFrequencyLogCap) * weights.serverFrequencyScale
        if (playedAtEpochMs == null) return base
        val playedAgeMs = ageMs(input.nowMs, playedAtEpochMs) ?: return base
        val recencyDecay = decay(playedAgeMs, weights.serverPlayedHalfLifeDays * DAY_MS)
        val retention = weights.serverPlayedMinRetention + (1.0 - weights.serverPlayedMinRetention) * recencyDecay
        return base * retention
    }

    private fun computeStarFactorAndBounce(
        song: Song,
        stats: SignalStats,
        nowMs: Long,
        weights: DailyRecommendationWeights,
    ): Pair<Double, Double> {
        if (!song.isStarred) return 0.0 to 0.0
        val starredAt = song.starredAtEpochMs ?: return 1.0 to 0.0
        val starAgeMs = ageMs(nowMs, starredAt) ?: return 1.0 to 0.0
        val factor = if (starAgeMs <= THIRTY_DAYS_MS) {
            1.0
        } else {
            val excessDays = (starAgeMs - THIRTY_DAYS_MS).toDouble() / DAY_MS
            val progress = (excessDays / 180.0).coerceIn(0.0, 1.0)
            1.0 - weights.starDecayMaxDrop * progress
        }
        val bounce = if (starAgeMs >= FORTY_FIVE_DAYS_MS && !stats.heardInLast30Days) weights.nostalgiaBounce else 0.0
        return factor to bounce
    }

    private fun hasStarredArtist(song: Song, starredArtistIds: Set<String>): Boolean {
        if (starredArtistIds.isEmpty()) return false
        if (song.artistId != null && song.artistId in starredArtistIds) return true
        return song.artists.any { it.id in starredArtistIds }
    }

    private fun durationAnomalyPenalty(song: Song, weights: DailyRecommendationWeights): Double {
        val durationMs = song.durationMs
        if (durationMs <= 0L) return 0.0
        if (durationMs < 20_000L) return weights.durationTinyPenalty
        if (durationMs < 45_000L) return weights.durationShortPenalty
        if (isClassicalGenre(song)) return 0.0
        if (durationMs > 30L * 60_000L) return weights.durationVeryLongPenalty
        if (durationMs > 15L * 60_000L) return weights.durationLongPenalty
        return 0.0
    }

    private fun isClassicalGenre(song: Song): Boolean = song.genres.any { raw ->
        val lowered = normalized(raw)
        CLASSICAL_GENRE_TOKENS.any { token -> token in lowered }
    }

    private fun computeResidualDislikePenalty(
        primaryArtist: String?,
        genres: Set<String>,
        affinity: Affinity,
        weights: DailyRecommendationWeights,
    ): Double {
        val artistOverflow = primaryArtist?.let { affinity.unabsorbedArtistDislike[it] } ?: 0.0
        val genreOverflow = genres.maxOfOrNull { affinity.unabsorbedGenreDislike[it] ?: 0.0 } ?: 0.0
        return weights.residualArtistDislikeWeight * artistOverflow + weights.residualGenreDislikeWeight * genreOverflow
    }

    private fun resolveReasonCode(
        song: Song,
        inUserPlaylist: Boolean,
        isSimilar: Boolean,
        frequency: Double,
        frequencyWeight: Double,
        artistContribution: Double,
        genreContribution: Double,
        bpmContribution: Double,
        composerLabelContribution: Double,
        eraContribution: Double,
        albumStarContribution: Double,
    ): String {
        if (song.isStarred) return "STARRED"
        if (inUserPlaylist) return "PLAYLIST"
        if (isSimilar) return "SIMILAR"
        if (frequency >= 0.25) return "FREQUENT"

        var bestCode = "DISCOVERY"
        var bestValue = 0.0
        fun consider(code: String, value: Double) {
            if (value > bestValue) {
                bestValue = value
                bestCode = code
            }
        }
        consider("ARTIST", artistContribution)
        consider("GENRE", genreContribution)
        consider("BPM_MATCH", bpmContribution)
        consider("COMPOSER_LABEL", composerLabelContribution)
        consider("ERA", eraContribution)
        consider("FREQUENT", frequencyWeight * frequency)
        consider("STARRED", albumStarContribution)
        return if (bestValue > 0.0) bestCode else "DISCOVERY"
    }

    private fun deduplicateRecordings(candidates: List<Candidate>): List<Candidate> {
        val representativeOrder = compareByDescending<Candidate> { it.song.isStarred }
            .thenByDescending { it.positiveWeight }
            .thenByDescending { it.score }
            .thenBy { it.song.id }
        val representatives = mutableListOf<Candidate>()
        // sameRecording only matches candidates sharing this key, so each candidate is compared
        // against the representatives of its own bucket; keyless candidates never match anything.
        val representativesByKey = HashMap<RecordingKey, MutableList<Candidate>>()
        for (candidate in candidates.sortedWith(representativeOrder)) {
            val key = recordingKey(candidate)
            if (key == null) {
                representatives += candidate
                continue
            }
            val bucket = representativesByKey.getOrPut(key) { mutableListOf() }
            if (bucket.none { sameRecording(it, candidate) }) {
                bucket += candidate
                representatives += candidate
            }
        }
        return representatives
    }

    private data class RecordingKey(
        val trackTitle: String,
        val primaryArtist: String,
        val releaseVersion: String,
        val originalReleaseDate: String,
    )

    private fun recordingKey(candidate: Candidate): RecordingKey? {
        if (candidate.song.durationMs <= 0L || candidate.trackTitle.isEmpty()) return null
        val artist = candidate.primaryArtist ?: return null
        return RecordingKey(candidate.trackTitle, artist, candidate.releaseVersion, candidate.originalReleaseDate)
    }

    private fun select(candidates: List<Candidate>, weights: DailyRecommendationWeights): List<SelectedSlot> {
        val primary = candidates.filterNot { it.inCooldown }
        val cooldown = candidates.filter { it.inCooldown }
        val state = SelectionState()

        if (primary.isNotEmpty()) {
            selectFromPool(primary, state, weights, reserveLanes = true)
        }
        if (cooldown.isNotEmpty() && state.selectedIds.size < MAX_RESULTS) {
            compactSlots(state)
            selectFromPool(cooldown, state, weights, reserveLanes = false)
        }
        return state.slots.filterNotNull()
    }

    private fun selectFromPool(
        pool: List<Candidate>,
        state: SelectionState,
        weights: DailyRecommendationWeights,
        reserveLanes: Boolean,
    ) {
        val targetSelected = minOf(MAX_RESULTS, state.selectedIds.size + pool.size)
        if (reserveLanes) {
            val familiar = pool.filter { it.familiar }
            if (familiar.isNotEmpty()) {
                val lanes = mapOf(
                    Lane.FAMILIAR to familiar,
                    Lane.ADJACENT to pool.filter { !it.familiar && it.styleMatch },
                    Lane.EXPLORE to pool.filter { !it.familiar && it.newArtist },
                )
                // Reserve slots first; an exhausted lane must not consume another lane's quota or
                // relax diversity while there are still strict choices in the full pool.
                schedule.forEachIndexed { slot, lane ->
                    if (state.slots[slot] == null) {
                        fillSlot(slot, lanes.getValue(lane), state, ConstraintLevel.STRICT, forcedLane = lane, weights = weights)
                    }
                    // An exhausted familiar lane yields to same-style songs before any relaxed fill.
                    if (state.slots[slot] == null && lane == Lane.FAMILIAR) {
                        fillSlot(slot, lanes.getValue(Lane.ADJACENT), state, ConstraintLevel.STRICT, forcedLane = Lane.ADJACENT, weights = weights)
                    }
                }
            }
        }
        for (level in ConstraintLevel.entries) {
            for (slot in state.slots.indices) {
                if (state.slots[slot] == null) {
                    fillSlot(slot, pool, state, level, forcedLane = null, weights = weights)
                }
            }
            if (state.selectedIds.size >= targetSelected) break
            // Append any later relaxed choices after the ordered, stricter selections.
            compactSlots(state)
        }
    }

    private fun compactSlots(state: SelectionState) {
        val ordered = state.slots.filterNotNull()
        state.slots.fill(null)
        ordered.forEachIndexed { index, chosen -> state.slots[index] = chosen }
    }

    private fun fillSlot(
        slot: Int,
        candidates: List<Candidate>,
        state: SelectionState,
        level: ConstraintLevel,
        forcedLane: Lane?,
        weights: DailyRecommendationWeights,
    ) {
        val prevSlot = (slot - 1 downTo 0).firstNotNullOfOrNull { state.slots[it] }
        val nextSlot = (slot + 1 until MAX_RESULTS).firstNotNullOfOrNull { state.slots[it] }
        val before = prevSlot?.candidate?.primaryArtist
        val after = nextSlot?.candidate?.primaryArtist

        val exploreLimits = if (forcedLane == Lane.EXPLORE && level == ConstraintLevel.STRICT) {
            val exploreSlots = state.slots.filterNotNull().filter { it.lane == Lane.EXPLORE }
            exploreSlots.flatMap { it.candidate.genreKeys }.groupingBy { it }.eachCount() to
                exploreSlots.mapNotNull { it.candidate.primaryArtist }.toSet()
        } else {
            emptyMap<String, Int>() to emptySet()
        }
        val (exploreGenreCounts, exploreArtists) = exploreLimits
        val eligible = candidates.asSequence()
            .filter { it.song.id !in state.selectedIds && canSelect(it, state, level, before, after, weights) }
            .filter { candidate ->
                candidate.genreKeys.none { (exploreGenreCounts[it] ?: 0) >= weights.exploreGenreCap } &&
                    candidate.primaryArtist !in exploreArtists
            }
            .take(6)
            .toList()
        val top = eligible.firstOrNull() ?: return

        val prevBpm = prevSlot?.candidate?.song?.bpm?.takeIf { it in BPM_MIN..BPM_MAX }
        val candidate = if (prevBpm == null || eligible.size == 1) {
            top
        } else {
            eligible
                .filter { top.score - it.score <= weights.bpmTransitionScoreGap }
                .maxWith(
                    compareBy<Candidate> { it.score + bpmTransitionBonus(prevBpm, it.song.bpm, weights) }
                        .thenComparing(candidateOrder.reversed()),
                )
        }

        val effectiveLane = when {
            forcedLane == Lane.ADJACENT && candidate.familiar -> Lane.FAMILIAR
            forcedLane != null -> forcedLane
            candidate.familiar -> Lane.FAMILIAR
            candidate.styleMatch && !candidate.newArtist -> Lane.ADJACENT
            candidate.newArtist -> Lane.EXPLORE
            else -> Lane.ADJACENT
        }
        state.slots[slot] = SelectedSlot(candidate, effectiveLane)
        state.selectedIds += candidate.song.id
        candidate.primaryArtist?.let { key -> state.artistCounts[key] = (state.artistCounts[key] ?: 0) + 1 }
        candidate.albumKey?.let { key -> state.albumCounts[key] = (state.albumCounts[key] ?: 0) + 1 }
        candidate.genreKeys.forEach { key -> state.genreCounts[key] = (state.genreCounts[key] ?: 0) + 1 }
    }

    private fun bpmTransitionBonus(
        prevBpm: Int,
        candidateBpm: Int?,
        weights: DailyRecommendationWeights,
    ): Double {
        val valid = candidateBpm?.takeIf { it in BPM_MIN..BPM_MAX } ?: return 0.0
        val diff = abs(valid - prevBpm)
        if (diff > BPM_TRANSITION_WINDOW) return 0.0
        return weights.bpmTransitionBonusMax * (1.0 - diff.toDouble() / (BPM_TRANSITION_WINDOW * 2.0))
    }

    private fun genreSpecificity(key: String, input: RankInput): Double {
        val share = input.genreCatalogShare[key] ?: return 1.0
        val weights = input.weights
        if (share <= 0.0 || share >= 1.0) return 1.0
        val reference = StrictMath.log(1.0 / weights.genreSpecificityReferenceShare)
        return (StrictMath.log(1.0 / share) / reference).coerceIn(weights.genreSpecificityFloor, 1.0)
    }

    private fun canSelect(
        candidate: Candidate,
        state: SelectionState,
        level: ConstraintLevel,
        before: String?,
        after: String?,
        weights: DailyRecommendationWeights,
    ): Boolean {
        val artist = candidate.primaryArtist
        if (level != ConstraintLevel.WITHOUT_ADJACENCY && artist != null && (artist == before || artist == after)) {
            return false
        }
        // Artist and album caps relax only when a small library cannot otherwise fill the slate.
        if (level == ConstraintLevel.STRICT || level == ConstraintLevel.WITHOUT_GENRE) {
            if (artist != null && (state.artistCounts[artist] ?: 0) >= weights.maxSongsPerArtist) return false
            val album = candidate.albumKey
            if (album != null && (state.albumCounts[album] ?: 0) >= 2) return false
        }
        return level != ConstraintLevel.STRICT || candidate.genreKeys.none { (state.genreCounts[it] ?: 0) >= 6 }
    }

    private fun sameRecording(first: Candidate, second: Candidate): Boolean {
        if (first.releaseVersion != second.releaseVersion) return false
        if (isCueTrack(first) || isCueTrack(second)) {
            if (first.cueSlice == null || first.cueSlice != second.cueSlice) return false
            if (first.song.cueFrameRate75Start != second.song.cueFrameRate75Start ||
                first.song.cueFrameRate75End != second.song.cueFrameRate75End ||
                first.song.cuePregapFrames75 != second.song.cuePregapFrames75
            ) return false
        }
        // Song.musicBrainzId can contain a release MBID (e.g. a Local tag fallback).
        // Without trusted recording provenance, use the conservative metadata match only.
        return first.song.durationMs > 0L && second.song.durationMs > 0L &&
            abs(first.song.durationMs - second.song.durationMs) <= 3_000L &&
            first.trackTitle.isNotEmpty() && first.trackTitle == second.trackTitle &&
            first.primaryArtist != null && first.primaryArtist == second.primaryArtist &&
            first.originalReleaseDate == second.originalReleaseDate
    }

    private fun isCueTrack(candidate: Candidate): Boolean = candidate.cueSlice != null ||
        candidate.song.cueFrameRate75Start != null || candidate.song.cueFrameRate75End != null ||
        candidate.song.cuePregapFrames75 != null

    private fun betterSong(first: Song, second: Song): Song {
        return if (compareSongQuality(first, second) >= 0) first else second
    }

    private fun compareSongQuality(first: Song, second: Song): Int {
        fun Boolean.asInt() = if (this) 1 else 0
        val qualityComparison = compareValuesBy(
            first,
            second,
            { it.isStarred.asInt() },
            { it.userRating ?: 0 },
            { it.playCount },
            { it.musicBrainzId?.isNotBlank() == true },
            { metadataCount(it) },
        )
        return if (qualityComparison != 0) qualityComparison else {
            stableSongKey(second).compareTo(stableSongKey(first))
        }
    }

    private fun metadataCount(song: Song): Int = listOf(
        song.albumId,
        song.albumTitle,
        song.artistId,
        song.coverArtId,
        song.musicFolderId,
        song.createdAtEpochMs?.toString(),
        song.musicBrainzId,
    ).count { !it.isNullOrBlank() }

    private fun isPositiveOutcome(outcome: ListenOutcome): Boolean = when (outcome) {
        ListenOutcome.QUALIFIED,
        ListenOutcome.COMPLETED,
        ListenOutcome.REPLAY,
        ListenOutcome.PLAY_NEXT,
        ListenOutcome.ADD_TO_PLAYLIST,
        -> true
        ListenOutcome.MID_ABANDON,
        ListenOutcome.EARLY_SKIP,
        ListenOutcome.DISLIKE,
        -> false
    }

    private fun outcomePriority(outcome: ListenOutcome): Int = when (outcome) {
        ListenOutcome.DISLIKE -> 8
        ListenOutcome.REPLAY -> 7
        ListenOutcome.COMPLETED -> 6
        ListenOutcome.ADD_TO_PLAYLIST -> 5
        ListenOutcome.QUALIFIED -> 4
        ListenOutcome.PLAY_NEXT -> 3
        ListenOutcome.EARLY_SKIP -> 2
        ListenOutcome.MID_ABANDON -> 1
    }

    private fun resolveDecade(song: Song, albumSignal: AlbumSignal?): Int? {
        val year = song.year?.takeIf { it in 1900..2100 }
            ?: parseYear(song.originalReleaseDate)
            ?: albumSignal?.year?.takeIf { it in 1900..2100 }
            ?: return null
        return (year / 10) * 10
    }

    private fun parseYear(raw: String?): Int? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.length < 4) return null
        return trimmed.take(4).toIntOrNull()?.takeIf { it in 1900..2100 }
    }

    private fun artistKeys(song: Song): Set<String> {
        // Album artists (e.g. a compilation's Various Artists) are not track artists.
        if (song.artists.isNotEmpty()) return song.artists.map { "id:${it.id}" }.toSet()
        song.artistId?.takeUnless(String::isBlank)?.let { return setOf("id:$it") }
        val fallback = normalized(song.displayArtist)
        return if (fallback.isEmpty()) emptySet() else setOf("name:$fallback")
    }

    private fun genreKeys(song: Song): Set<String> = song.genres
        .map(::normalized)
        .filter(String::isNotEmpty)
        .map { "genre:$it" }
        .toSet()

    private fun composerKeys(song: Song): Set<String> = song.composers
        .map(::normalized)
        .filter(String::isNotEmpty)
        .toSet()

    private fun labelKey(song: Song): String? =
        song.recordLabel?.let(::normalized)?.takeIf(String::isNotEmpty)

    private fun albumKey(song: Song, artist: String?): String? {
        song.albumId?.takeUnless(String::isBlank)?.let { return "id:$it" }
        val title = normalized(song.albumTitle.orEmpty())
        return if (artist != null && title.isNotEmpty()) "title:${artist.length}:$artist$title" else null
    }

    private fun ageMs(nowMs: Long, timestampMs: Long): Long? =
        if (timestampMs > nowMs) null else (nowMs - timestampMs).takeIf { it >= 0L }

    private fun decay(ageMs: Long, halfLifeMs: Double): Double = StrictMath.pow(2.0, -ageMs / halfLifeMs)

    private fun normalizeLog(value: Double, cap: Double): Double {
        if (value <= 0.0) return 0.0
        return (StrictMath.log1p(value) / StrictMath.log1p(cap)).coerceIn(0.0, 1.0)
    }

    private fun affinityValue(value: Double, saturationK: Double): Double = value / (value + saturationK)

    private fun normalized(value: String): String = Normalizer
        .normalize(value, Normalizer.Form.NFKC)
        .trim()
        .lowercase(Locale.ROOT)

    // Include the complete projection, not just score fields: rank returns Song, not songId.
    // Length prefixes distinguish nullable/empty fields and names containing delimiters.
    private fun stableSongKey(song: Song): String = buildString {
        fun field(value: Any?) {
            val text = value?.toString()
            append(text?.length ?: -1).append(':')
            if (text != null) append(text)
        }
        with(song) {
            listOf(
                title, albumId, albumTitle, displayArtist, artistId, displayAlbumArtist, coverArtId,
                trackNumber, discNumber, year, durationMs, sizeBytes, suffix, contentType, bitRateKbps,
                bitDepth, samplingRateHz, channelCount, replayGain, playCount, isStarred, starredAtEpochMs,
                userRating, path, musicFolderId, isExplicit, createdAtEpochMs, relativeDirectoryPath,
                fileName, isHiRes, recordLabel, catalogNumber, releaseVersion, originalReleaseDate,
                musicBrainzId, dynamicRangeDr, dynamicRangeSource, cueFrameRate75Start,
                cueFrameRate75End, cuePregapFrames75, bpm,
            ).forEach(::field)
            listOf(artists, albumArtists).forEach { refs ->
                field(refs.size)
                refs.forEach { field(it.id); field(it.name) }
            }
            listOf(genres, composers).forEach { names ->
                field(names.size)
                names.forEach(::field)
            }
        }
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

    // Avalanche before extracting the jitter bits; adjacent IDs otherwise get correlated jitter.
    private fun mixHash(value: Long): Long {
        var mixed = (value xor (value ushr 30)) * -4658895280553007687L
        mixed = (mixed xor (mixed ushr 27)) * -7723592293110705685L
        return mixed xor (mixed ushr 31)
    }

    // Discovery slots lead the slate; familiar and same-style slots alternate after them.
    private val schedule = buildList {
        repeat(6) { add(Lane.EXPLORE) }
        repeat(8) {
            add(Lane.FAMILIAR)
            add(Lane.ADJACENT)
        }
        repeat(2) { add(Lane.FAMILIAR) }
    }

    private fun unitHash(value: Long): Double = (value ushr 11).toDouble() / 9_007_199_254_740_992.0

    private val candidateOrder = Comparator<Candidate> { first, second ->
        when {
            first.score > second.score -> -1
            first.score < second.score -> 1
            first.tieBreak < second.tieBreak -> -1
            first.tieBreak > second.tieBreak -> 1
            else -> first.song.id.compareTo(second.song.id)
        }
    }

    private const val FNV_OFFSET = -3750763034362895579L
    private const val CATEGORY_KEY_PREFIX = "cat:"
    private const val FNV_PRIME = 1_099_511_628_211L
}
