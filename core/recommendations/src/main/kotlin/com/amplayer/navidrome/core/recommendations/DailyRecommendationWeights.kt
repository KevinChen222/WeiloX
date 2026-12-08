package com.amplayer.navidrome.core.recommendations

/**
 * Centralized scoring, decay, affinity, and penalty weights for [DailyRecommendationRanker].
 *
 * Defaults preserve the established baseline behavior while allowing offline replay tuning
 * and targeted unit-test injection.
 */
data class DailyRecommendationWeights(
    // Event base weights & half-lives
    val replayEventWeight: Double = 1.50,
    val completedEventWeight: Double = 1.35,
    val addToPlaylistEventWeight: Double = 1.20,
    val qualifiedEventWeight: Double = 1.00,
    val playNextEventWeight: Double = 0.85,
    val earlySkipEventWeight: Double = 1.00,
    val midAbandonEventWeight: Double = 0.35,
    val positiveEventHalfLifeDays: Double = 30.0,
    val addToPlaylistHalfLifeDays: Double = 45.0,
    val earlySkipHalfLifeDays: Double = 7.0,
    val midAbandonHalfLifeDays: Double = 14.0,

    // Cold-start & affinity construction
    val legacyHistoryWeight: Double = 0.45,
    val legacyHistoryHalfLifeDays: Double = 60.0,
    val starredTagWeight: Double = 0.35,
    val playlistTagWeight: Double = 0.45,
    val dislikeAffinityPenalty: Double = 0.35,
    val unabsorbedDislikeCap: Double = 0.70,
    val decadeBleedFactor: Double = 0.35,
    val affinitySaturationK: Double = 4.0,
    val bpmPeakSaturationK: Double = 2.0,

    // Frequency & server play-recency fusion
    val deviceFrequencyLogCap: Double = 20.0,
    val serverFrequencyLogCap: Double = 100.0,
    val serverFrequencyScale: Double = 0.60,
    val serverPlayedHalfLifeDays: Double = 45.0,
    val serverPlayedMinRetention: Double = 0.35,
    val freshnessHalfLifeDays: Double = 30.0,

    // Positive score weights
    val starWeight: Double = 2.40,
    val starDecayMaxDrop: Double = 0.35,
    val nostalgiaBounce: Double = 0.20,
    val frequencyWeight: Double = 1.30,
    val artistWeight: Double = 1.20,
    val genreWeight: Double = 0.75,
    val freshnessWeight: Double = 0.45,
    val exploreWeight: Double = 0.60,
    val exploreExposedFactor: Double = 0.50,
    val albumStarWhenSongStarredWeight: Double = 0.25,
    val albumStarWhenSongUnstarredWeight: Double = 0.55,
    val albumHeatWeight: Double = 0.35,
    val albumHeatLogCap: Double = 200.0,
    val starredArtistWeight: Double = 0.50,
    val eraWeight: Double = 0.40,
    val composerWeight: Double = 0.45,
    val labelWeight: Double = 0.35,
    val playlistWeight: Double = 0.75,
    val similarWeight: Double = 0.85,
    val bpmWeight: Double = 0.55,
    val tieBreakWeight: Double = 0.10,

    // Explicit star-rating adjustments (never overrides DISLIKE hard filter)
    val fiveStarRatingBoost: Double = 0.80,
    val fourStarRatingBoost: Double = 0.35,
    val oneStarRatingPenalty: Double = 0.75,

    // Penalty weights
    val skipPenaltyWeight: Double = 1.80,
    val recentListenPenalty: Double = 0.90,
    val exposedPenalty: Double = 0.55,
    val familiarRecentListenExtraPenalty: Double = 0.45,
    val familiarExposedExtraPenalty: Double = 0.35,
    val durationTinyPenalty: Double = 2.60,
    val durationShortPenalty: Double = 1.60,
    val durationVeryLongPenalty: Double = 2.20,
    val durationLongPenalty: Double = 1.20,
    val residualArtistDislikeWeight: Double = 0.50,
    val residualGenreDislikeWeight: Double = 0.35,

    // Exposure cooldown & linear recovery
    val exposureCooldownDays: Int = 30,
    val exposureRecoveryDays: Int = 15,
    val exposureCooldownPenalty: Double = 6.0,
    val exposureRecoveryPenalty: Double = 0.85,

    // Slot ordering & BPM transition
    val bpmTransitionBonusMax: Double = 0.18,
    val bpmTransitionScoreGap: Double = 0.25,
) {
    init {
        require(positiveEventHalfLifeDays > 0.0) { "positiveEventHalfLifeDays must be > 0" }
        require(addToPlaylistHalfLifeDays > 0.0) { "addToPlaylistHalfLifeDays must be > 0" }
        require(earlySkipHalfLifeDays > 0.0) { "earlySkipHalfLifeDays must be > 0" }
        require(midAbandonHalfLifeDays > 0.0) { "midAbandonHalfLifeDays must be > 0" }
        require(legacyHistoryHalfLifeDays > 0.0) { "legacyHistoryHalfLifeDays must be > 0" }
        require(serverPlayedHalfLifeDays > 0.0) { "serverPlayedHalfLifeDays must be > 0" }
        require(freshnessHalfLifeDays > 0.0) { "freshnessHalfLifeDays must be > 0" }
        require(affinitySaturationK > 0.0) { "affinitySaturationK must be > 0" }
        require(bpmPeakSaturationK > 0.0) { "bpmPeakSaturationK must be > 0" }
        require(deviceFrequencyLogCap > 0.0) { "deviceFrequencyLogCap must be > 0" }
        require(serverFrequencyLogCap > 0.0) { "serverFrequencyLogCap must be > 0" }
        require(albumHeatLogCap > 0.0) { "albumHeatLogCap must be > 0" }
        require(serverPlayedMinRetention in 0.0..1.0) { "serverPlayedMinRetention must be in 0.0..1.0" }
        require(exposureCooldownDays >= 0) { "exposureCooldownDays must be >= 0" }
        require(exposureRecoveryDays >= 0) { "exposureRecoveryDays must be >= 0" }
        require(exposureCooldownPenalty >= 0.0) { "exposureCooldownPenalty must be >= 0" }
        require(exposureRecoveryPenalty >= 0.0) { "exposureRecoveryPenalty must be >= 0" }
    }
}
