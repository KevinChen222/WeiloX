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
    val addToPlaylistEventWeight: Double = 2.50,
    val qualifiedEventWeight: Double = 1.00,
    val playNextEventWeight: Double = 0.85,
    val earlySkipEventWeight: Double = 1.00,
    val midAbandonEventWeight: Double = 0.35,
    val positiveEventHalfLifeDays: Double = 30.0,
    val addToPlaylistHalfLifeDays: Double = 60.0,
    val earlySkipHalfLifeDays: Double = 7.0,
    val midAbandonHalfLifeDays: Double = 14.0,

    // Cold-start & affinity construction
    val legacyHistoryWeight: Double = 0.45,
    val legacyHistoryHalfLifeDays: Double = 60.0,
    val starredTagWeight: Double = 0.35,
    val playlistTagWeight: Double = 0.80,
    // Raw negative style evidence per signal, subtracted from the positive tag weight before
    // saturation. Skip-style signals only count on songs without their own positive history.
    val dislikeAffinityPenalty: Double = 1.35,
    val earlySkipStyleWeight: Double = 0.60,
    val midAbandonStyleWeight: Double = 0.45,
    val shortPlayStyleWeight: Double = 0.30,
    // A QUALIFIED play counts as a short play when both limits are below these thresholds.
    val shortPlayMaxHeardMs: Long = 45_000L,
    val shortPlayMaxFraction: Double = 0.35,
    val unabsorbedDislikeCap: Double = 0.85,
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
    val residualArtistDislikeWeight: Double = 0.90,
    val residualGenreDislikeWeight: Double = 1.00,

    // Songs in a user playlist are never re-recommended within this many days of exposure.
    val playlistRepeatCooldownDays: Int = 30,

    // Exposure cooldown & linear recovery
    val exposureCooldownDays: Int = 30,
    val exposureRecoveryDays: Int = 15,
    val exposureCooldownPenalty: Double = 6.0,
    val exposureRecoveryPenalty: Double = 0.85,
    // Familiar songs outside user playlists use this shorter cooldown.
    val familiarExposureCooldownDays: Int = 7,

    // Cross-day artist rotation: penalty grows with the number of the
    // artist's songs exposed within the window, reaching the full weight at the saturation count.
    val artistFatigueWindowDays: Int = 7,
    val artistFatigueWeight: Double = 1.20,
    val artistFatigueSaturation: Double = 6.0,

    // At most this many discovery slots may share one genre or style category.
    val exploreGenreCap: Int = 2,
    // At most this many songs by one primary artist per daily slate (relaxed only when a small
    // library cannot fill the slate otherwise).
    val maxSongsPerArtist: Int = 2,
    // A liked song the listener cut off is treated as overplayed and rests this long.
    val fatigueSkipCooldownDays: Int = 21,
    // Genre affinity is scaled by ln(1/share)/ln(1/reference), clamped to [floor, 1]: genres at or
    // below the reference catalog share keep full weight, broader genres are damped.
    val genreSpecificityReferenceShare: Double = 0.12,
    val genreSpecificityFloor: Double = 0.35,
    // Score offset by inferred track language (see RecommendationTrackTraits.languageKey) for
    // songs outside the familiar lane: Japanese a little less, Latin-script (mostly English) more.
    val languageBias: Map<String, Double> = mapOf("ja" to -0.06, "en" to 0.01),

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
