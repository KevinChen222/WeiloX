package com.amplayer.navidrome.core.recommendations

import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.Song
import kotlin.math.abs

internal data class Candidate(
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

/**
 * Pure JVM candidate filtering, scoring, and recording deduplication for [DailyRecommendationRanker].
 */
internal object CandidateScorer {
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

    private data class RecordingKey(
        val trackTitle: String,
        val primaryArtist: String,
        val releaseVersion: String,
        val originalReleaseDate: String,
    )

    val candidateOrder = Comparator<Candidate> { first, second ->
        when {
            first.score > second.score -> -1
            first.score < second.score -> 1
            first.tieBreak < second.tieBreak -> -1
            first.tieBreak > second.tieBreak -> 1
            else -> first.song.id.compareTo(second.song.id)
        }
    }

    fun buildCandidates(
        scopedSongs: List<Song>,
        signalStats: Map<String, SignalStats>,
        affinity: Affinity,
        input: RankInput,
        seed: Long,
        artistExposureCounts: Map<String, Int>,
    ): List<Candidate> {
        val seedPrefixHash = DailyRecommendationRanker.fnvUpdatePart(
            DailyRecommendationRanker.FNV_OFFSET,
            seed.toString(),
        )
        return scopedSongs
            .filter { song ->
                val stats = signalStats[song.id]
                (stats?.skipsInLastSevenDays ?: 0) < 2 && stats?.disliked != true &&
                    !isRejectedDiscovery(song, stats, input) &&
                    !isBlockedPlaylistRepeat(song, input) &&
                    !isUnwantedVersion(song, stats, input)
            }
            .map { song -> candidateFor(song, signalStats[song.id], affinity, input, seedPrefixHash, artistExposureCounts) }
            .let(::deduplicateRecordings)
            .sortedWith(candidateOrder)
    }

    // A song the listener cut off and never otherwise enjoyed is not offered again while the
    // rejection is within the event retention window. A liked song that was cut off is treated
    // as overplayed and rests for the fatigue cooldown instead.
    private fun isRejectedDiscovery(song: Song, stats: SignalStats?, input: RankInput): Boolean {
        if (stats == null || stats.rejections == 0) return false
        val liked = stats.positiveWeight > 0.0 || song.isStarred || song.id in input.userPlaylistSongIds
        if (!liked) return true
        return stats.latestRejectionAgeMs <= input.weights.fatigueSkipCooldownDays * DailyRecommendationRanker.DAY_MS
    }

    private fun isBlockedPlaylistRepeat(song: Song, input: RankInput): Boolean {
        if (song.id !in input.userPlaylistSongIds) return false
        val daysAgo = DailyRecommendationRanker.effectiveExposureDaysAgo(song.id, input) ?: return false
        return daysAgo <= input.weights.playlistRepeatCooldownDays
    }

    // Remix, live, instrumental and spoken versions are only kept when the listener chose them.
    private fun isUnwantedVersion(song: Song, stats: SignalStats?, input: RankInput): Boolean {
        if (song.isStarred || song.id in input.userPlaylistSongIds || (stats?.positiveWeight ?: 0.0) > 0.0) return false
        return RecommendationTrackTraits.isVersionVariant(song)
    }

    private fun candidateFor(
        song: Song,
        stats: SignalStats?,
        affinity: Affinity,
        input: RankInput,
        seedPrefixHash: Long,
        artistExposureCounts: Map<String, Int>,
    ): Candidate {
        val weights = input.weights
        val actualStats = stats ?: SignalStats()
        val artists = DailyRecommendationRanker.artistKeys(song)
        val primaryArtist = artists.firstOrNull()
        val albumSignal = song.albumId?.let(input.albumSignals::get)
        val songSignal = input.songSignals[song.id]
        val decade = DailyRecommendationRanker.resolveDecade(song, albumSignal)
        val rawGenreKeys = DailyRecommendationRanker.genreKeys(song)
        val genres = DailyRecommendationRanker.styleKeys(
            song = song,
            input = input,
            genres = rawGenreKeys,
            decade = decade,
        )

        val artistScore = artists.maxOfOrNull { affinity.artists[it] ?: 0.0 } ?: 0.0
        val genreScore = genres.maxOfOrNull { (affinity.genres[it] ?: 0.0) * genreSpecificity(it, input) } ?: 0.0
        val eraScore = decade?.let { affinity.decades[it] ?: 0.0 } ?: 0.0
        val composerScore = DailyRecommendationRanker.composerKeys(song).maxOfOrNull { affinity.composers[it] ?: 0.0 } ?: 0.0
        val labelScore = DailyRecommendationRanker.labelKey(song)?.let { affinity.labels[it] ?: 0.0 } ?: 0.0
        val bpmScore = scoreBpm(song.bpm, affinity.bpmPeaks)

        val deviceFrequency = normalizeLog(actualStats.positiveWeight, weights.deviceFrequencyLogCap)
        val serverFrequency = computeServerFrequency(song, songSignal?.playedAtEpochMs, input)
        val frequency = maxOf(deviceFrequency, serverFrequency)

        val ageMs = song.createdAtEpochMs?.let { DailyRecommendationRanker.ageMs(input.nowMs, it) }
        val freshness = ageMs?.let { DailyRecommendationRanker.decay(it, weights.freshnessHalfLifeDays * DailyRecommendationRanker.DAY_MS) } ?: 0.0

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
        val exposureDaysAgo = DailyRecommendationRanker.effectiveExposureDaysAgo(song.id, input)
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

        val tieBreak = DailyRecommendationRanker.mixHash(
            DailyRecommendationRanker.fnvUpdatePart(seedPrefixHash, song.id),
        )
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
            weights.tieBreakWeight * DailyRecommendationRanker.unitHash(tieBreak)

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
            trackTitle = DailyRecommendationRanker.normalized(song.title),
            releaseVersion = DailyRecommendationRanker.normalized(song.releaseVersion.orEmpty()),
            originalReleaseDate = DailyRecommendationRanker.normalized(song.originalReleaseDate.orEmpty()),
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
            genreKeys = rawGenreKeys,
            albumKey = DailyRecommendationRanker.albumKey(song, primaryArtist),
            reasonCode = reasonCode,
            inCooldown = inCooldown,
            styleMatch = genreScore > 0.0 || artistScore > 0.0 || hasStarredArtist || isSimilar,
            newArtist = artistScore <= 0.0 && !hasStarredArtist && !isSimilar,
        )
    }

    private fun scoreBpm(bpm: Int?, peaks: List<BpmPeak>): Double {
        val valid = bpm?.takeIf { it in DailyRecommendationRanker.BPM_MIN..DailyRecommendationRanker.BPM_MAX } ?: return 0.0
        if (peaks.isEmpty()) return 0.0
        var best = 0.0
        for (peak in peaks) {
            val direct = gaussian(valid.toDouble(), peak.center, DailyRecommendationRanker.BPM_CLUSTER_SIGMA)
            val half = 0.5 * gaussian(valid * 2.0, peak.center, DailyRecommendationRanker.BPM_CLUSTER_SIGMA)
            val dbl = 0.5 * gaussian(valid * 0.5, peak.center, DailyRecommendationRanker.BPM_CLUSTER_SIGMA)
            val match = maxOf(direct, half, dbl) * peak.strength
            if (match > best) best = match
        }
        return best.coerceIn(0.0, 1.0)
    }

    private fun gaussian(value: Double, center: Double, sigma: Double): Double {
        val z = (value - center) / sigma
        return StrictMath.exp(-0.5 * z * z)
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
        val playedAgeMs = DailyRecommendationRanker.ageMs(input.nowMs, playedAtEpochMs) ?: return base
        val recencyDecay = DailyRecommendationRanker.decay(playedAgeMs, weights.serverPlayedHalfLifeDays * DailyRecommendationRanker.DAY_MS)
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
        val starAgeMs = DailyRecommendationRanker.ageMs(nowMs, starredAt) ?: return 1.0 to 0.0
        val factor = if (starAgeMs <= DailyRecommendationRanker.THIRTY_DAYS_MS) {
            1.0
        } else {
            val excessDays = (starAgeMs - DailyRecommendationRanker.THIRTY_DAYS_MS).toDouble() / DailyRecommendationRanker.DAY_MS
            val progress = (excessDays / 180.0).coerceIn(0.0, 1.0)
            1.0 - weights.starDecayMaxDrop * progress
        }
        val bounce = if (starAgeMs >= DailyRecommendationRanker.FORTY_FIVE_DAYS_MS && !stats.heardInLast30Days) {
            weights.nostalgiaBounce
        } else {
            0.0
        }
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
        val lowered = DailyRecommendationRanker.normalized(raw)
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

    private fun recordingKey(candidate: Candidate): RecordingKey? {
        if (candidate.song.durationMs <= 0L || candidate.trackTitle.isEmpty()) return null
        val artist = candidate.primaryArtist ?: return null
        return RecordingKey(candidate.trackTitle, artist, candidate.releaseVersion, candidate.originalReleaseDate)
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

    private fun genreSpecificity(key: String, input: RankInput): Double {
        val share = input.genreCatalogShare[key] ?: return 1.0
        val weights = input.weights
        if (share <= 0.0 || share >= 1.0) return 1.0
        val reference = StrictMath.log(1.0 / weights.genreSpecificityReferenceShare)
        return (StrictMath.log(1.0 / share) / reference).coerceIn(weights.genreSpecificityFloor, 1.0)
    }

    private fun normalizeLog(value: Double, cap: Double): Double {
        if (value <= 0.0) return 0.0
        return (StrictMath.log1p(value) / StrictMath.log1p(cap)).coerceIn(0.0, 1.0)
    }
}
