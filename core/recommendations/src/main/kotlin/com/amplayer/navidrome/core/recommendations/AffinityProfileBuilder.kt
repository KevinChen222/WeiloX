package com.amplayer.navidrome.core.recommendations

import com.amplayer.navidrome.core.model.DailyRecommendationRollover
import com.amplayer.navidrome.core.model.Song
import java.time.Instant
import kotlin.math.abs

internal data class AcceptedSignal(
    val signal: ListenSignal,
    val ageMs: Long,
    val weight: Double,
    val positive: Boolean,
    /** A QUALIFIED play cut off early; treated as weak negative style evidence, not a listen. */
    val shortPlay: Boolean = false,
)

internal data class SignalStats(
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

internal data class BpmPeak(
    val center: Double,
    val strength: Double,
)

internal data class Affinity(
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

/**
 * Pure JVM signal aggregation and affinity profile builder for [DailyRecommendationRanker].
 * Handles playback/intent signal filtering, permanent DISLIKE exclusions, saturated positive
 * affinities, BPM cluster peaks, and learned negative style/artist aversion profiles.
 */
internal object AffinityProfileBuilder {
    private const val NINETY_DAYS_MS = 90L * DailyRecommendationRanker.DAY_MS
    private const val ONE_EIGHTY_DAYS_MS = 180L * DailyRecommendationRanker.DAY_MS
    private const val FORTY_EIGHT_HOURS_MS = 2L * DailyRecommendationRanker.DAY_MS
    private const val FOURTEEN_DAYS_MS = 14L * DailyRecommendationRanker.DAY_MS
    private const val SEVEN_DAYS_MS = 7L * DailyRecommendationRanker.DAY_MS
    private const val BPM_MIN_CLUSTER_SEPARATION = 18.0
    private const val CATEGORY_KEY_PREFIX = "cat:"

    fun collectAcceptedSignals(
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
            val ageMs = DailyRecommendationRanker.ageMs(input.nowMs, signal.occurredAtMs) ?: continue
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
            val positiveHalfLifeMs = weights.positiveEventHalfLifeDays * DailyRecommendationRanker.DAY_MS
            if (isShortPlay) {
                accepted += AcceptedSignal(
                    signal = signal,
                    ageMs = ageMs,
                    weight = weights.shortPlayStyleWeight * DailyRecommendationRanker.decay(ageMs, positiveHalfLifeMs),
                    positive = false,
                    shortPlay = true,
                )
                continue
            }
            val (baseWeight, halfLifeMs) = when (outcome) {
                ListenOutcome.REPLAY -> weights.replayEventWeight to positiveHalfLifeMs
                ListenOutcome.COMPLETED -> weights.completedEventWeight to positiveHalfLifeMs
                ListenOutcome.ADD_TO_PLAYLIST -> weights.addToPlaylistEventWeight to (weights.addToPlaylistHalfLifeDays * DailyRecommendationRanker.DAY_MS)
                ListenOutcome.QUALIFIED -> weights.qualifiedEventWeight to positiveHalfLifeMs
                ListenOutcome.PLAY_NEXT -> weights.playNextEventWeight to positiveHalfLifeMs
                ListenOutcome.EARLY_SKIP -> weights.earlySkipEventWeight to (weights.earlySkipHalfLifeDays * DailyRecommendationRanker.DAY_MS)
                ListenOutcome.MID_ABANDON -> weights.midAbandonEventWeight to (weights.midAbandonHalfLifeDays * DailyRecommendationRanker.DAY_MS)
                ListenOutcome.DISLIKE -> 1.00 to NINETY_DAYS_MS.toDouble()
            }
            accepted += AcceptedSignal(
                signal = signal,
                ageMs = ageMs,
                weight = baseWeight * DailyRecommendationRanker.decay(ageMs, halfLifeMs),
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

    fun collectLegacyHistoryWeights(
        input: RankInput,
        songs: Map<String, Song>,
    ): Map<String, Double> {
        if (input.legacyHistoryTimestamps.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, Double>()
        for (songId in input.legacyHistoryTimestamps.keys.sorted()) {
            if (songId !in songs) continue
            val ts = input.legacyHistoryTimestamps[songId] ?: continue
            val ageMs = DailyRecommendationRanker.ageMs(input.nowMs, ts) ?: continue
            if (ageMs > ONE_EIGHTY_DAYS_MS) continue
            val weight = input.weights.legacyHistoryWeight *
                DailyRecommendationRanker.decay(ageMs, input.weights.legacyHistoryHalfLifeDays * DailyRecommendationRanker.DAY_MS)
            if (weight > 0.0) result[songId] = weight
        }
        return result
    }

    fun buildSignalStats(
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
                    if (accepted.ageMs <= DailyRecommendationRanker.THIRTY_DAYS_MS) songStats.heardInLast30Days = true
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

    fun buildAffinity(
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
            val artists = DailyRecommendationRanker.artistKeys(song)
            val genres = DailyRecommendationRanker.styleKeys(song, input)
            val composers = DailyRecommendationRanker.composerKeys(song)
            val label = DailyRecommendationRanker.labelKey(song)
            val decade = DailyRecommendationRanker.resolveDecade(song, song.albumId?.let(input.albumSignals::get))
            val bpm = song.bpm?.takeIf { it in DailyRecommendationRanker.BPM_MIN..DailyRecommendationRanker.BPM_MAX }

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
            DailyRecommendationRanker.artistKeys(song).firstOrNull()?.let { primary ->
                artistNegative[primary] = (artistNegative[primary] ?: 0.0) + weight
            }
            val genres = DailyRecommendationRanker.styleKeys(song, input)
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
        val positiveHalfLifeMs = weights.positiveEventHalfLifeDays * DailyRecommendationRanker.DAY_MS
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
            addNegativeTags(song, styleWeight * DailyRecommendationRanker.decay(accepted.ageMs, positiveHalfLifeMs))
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

    private fun buildBpmPeaks(bpmWeights: Map<Int, Double>, saturationK: Double): List<BpmPeak> {
        if (bpmWeights.isEmpty()) return emptyList()
        val sortedBpms = bpmWeights.keys.sorted()

        fun smoothedWeight(center: Int): Double {
            var total = 0.0
            for (bpm in sortedBpms) {
                val w = bpmWeights[bpm] ?: continue
                val diff = (bpm - center) / DailyRecommendationRanker.BPM_CLUSTER_SIGMA
                total += w * StrictMath.exp(-0.5 * diff * diff)
            }
            return total
        }

        fun peakAt(center: Int): BpmPeak {
            var weightedBpm = 0.0
            var totalWeight = 0.0
            for (bpm in sortedBpms) {
                if (abs(bpm - center) <= DailyRecommendationRanker.BPM_CLUSTER_SIGMA) {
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

    private fun affinityValue(value: Double, saturationK: Double): Double = value / (value + saturationK)
}
