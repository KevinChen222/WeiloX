package com.amplayer.navidrome.ui.home

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.HomeTopPickAlbumCandidate
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.HomeShelfItem
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.ln
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Pure, deterministic multi-dimensional album selector for Home "Top Picks for You".
 *
 * Scores up to [MAX_CANDIDATES] Room candidates across Bayesian-smoothed user ratings,
 * album/track favorites, log-damped total & 30-day effective play counts, low-rating penalties,
 * 24-hour & Recently Played cooldowns, and album completeness, then fills 6–8 diversified Hero
 * cards across 5 semantic buckets with bilingual eyebrow tokens and graceful cold-start fallback.
 */
internal object HomeTopPicksSelector {

    const val MAX_CANDIDATES: Int = 200
    const val DEFAULT_TARGET_COUNT: Int = 8
    const val MAX_ALBUMS_PER_ARTIST: Int = 2

    private const val DAY_MS: Long = 24L * 60L * 60L * 1_000L
    private const val REDISCOVER_MIN_IDLE_MS: Long = 30L * DAY_MS
    private const val REDISCOVER_BONUS_CAP_DAYS: Double = 180.0
    private const val NEWLY_ADDED_WINDOW_MS: Long = 14L * DAY_MS

    private const val BAYESIAN_PRIOR_COUNT: Double = 3.0
    private const val BAYESIAN_PRIOR_RATING: Double = 3.0

    private const val W_RATE: Double = 3.2
    private const val W_STAR: Double = 2.4
    private const val W_PLAY: Double = 1.4
    private const val W_RECENT_30D: Double = 1.2
    private const val W_LOW_RATING: Double = 2.5
    private const val W_COOLDOWN_24H: Double = 1.0

    private const val STAR_ALBUM_WEIGHT: Double = 0.6
    private const val STAR_SONG_RATIO_WEIGHT: Double = 0.4
    private const val RECENT_TOP2_COOLDOWN: Double = 1.5
    private const val COVER_COMPLETENESS_BONUS: Double = 0.45
    private const val MULTI_TRACK_COMPLETENESS_BONUS: Double = 0.25
    private const val JITTER_AMPLITUDE: Double = 0.08

    private data class ScoredCandidate(
        val raw: HomeTopPickAlbumCandidate,
        val trackCount: Int,
        val totalPlays: Long,
        val avgRating: Double,
        val bayesianRatingScore: Double,
        val starScore: Double,
        val lowRatio: Double,
        val cooldownPenalty: Double,
        val baseScore: Double,
        val jitterUnit: Double,
        val jitteredScore: Double,
        val hasCover: Boolean,
        val normalizedCoverArtId: String?,
        val artistDiversityKey: String?,
        val normalizedGenres: List<String>,
        val isRecentTop2: Boolean,
    ) {
        val album: Album get() = raw.album
        val lastPlayedAtEpochMs: Long? get() = raw.lastPlayedAtEpochMs
        val isHighRated: Boolean get() = raw.ratedSongCount > 0 && avgRating >= 4.0 && lowRatio < 0.5
        val isFavorite: Boolean get() = album.isStarred || raw.starredSongCount > 0
        val isHeavilyDisliked: Boolean get() = lowRatio >= 0.5 && !album.isStarred
    }

    /**
     * Loads bounded Room candidates on [ioDispatcher] and computes Top Picks Hero items.
     */
    suspend fun loadFromRepository(
        libraryRepository: LibraryRepository,
        serverId: ServerId,
        musicFolderId: String?,
        recentAlbums: List<Album>,
        nowMs: Long,
        refreshSeed: Int = 0,
        targetCount: Int = DEFAULT_TARGET_COUNT,
        zoneId: ZoneId = ZoneId.systemDefault(),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): ImmutableList<HomeShelfItem> = withContext(ioDispatcher) {
        val epochDay = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate().toEpochDay()
        val candidates = runSuspendCatching {
            libraryRepository.loadTopPickAlbumCandidates(
                serverId = serverId,
                musicFolderId = musicFolderId,
                nowEpochMs = nowMs,
                dailySeed = epochDay,
                maxCandidates = MAX_CANDIDATES,
            )
        }.getOrDefault(emptyList())
        if (candidates.isEmpty()) return@withContext persistentListOf()
        val recentTop2 = recentAlbums.take(2).mapTo(HashSet(2)) { it.id }
        select(
            candidates = candidates,
            nowMs = nowMs,
            localDateEpochDay = epochDay,
            refreshSeed = refreshSeed,
            recentTopAlbumIds = recentTop2,
            targetCount = targetCount,
        )
    }

    /**
     * Evaluates [candidates] and selects up to [targetCount] (default 8) diversified album Hero cards.
     */
    fun select(
        candidates: List<HomeTopPickAlbumCandidate>,
        nowMs: Long,
        localDateEpochDay: Long,
        refreshSeed: Int = 0,
        recentTopAlbumIds: Set<String> = emptySet(),
        targetCount: Int = DEFAULT_TARGET_COUNT,
    ): ImmutableList<HomeShelfItem> {
        if (candidates.isEmpty() || targetCount <= 0) return persistentListOf()

        val bounded = if (candidates.size > MAX_CANDIDATES) candidates.take(MAX_CANDIDATES) else candidates
        val scored = bounded.map { candidate ->
            scoreCandidate(
                candidate = candidate,
                localDateEpochDay = localDateEpochDay,
                refreshSeed = refreshSeed,
                recentTopAlbumIds = recentTopAlbumIds,
            )
        }

        val picked = ArrayList<HomeShelfItem>(minOf(targetCount, scored.size))
        val usedAlbumIds = HashSet<String>(targetCount * 2)
        val usedCoverArtIds = HashSet<String>(targetCount * 2)
        val artistCounts = HashMap<String, Int>(targetCount * 2)

        fun tryPick(item: ScoredCandidate, eyebrow: String): Boolean {
            if (picked.size >= targetCount) return false
            if (item.album.id in usedAlbumIds) return false
            val coverKey = item.normalizedCoverArtId
            if (coverKey != null && coverKey in usedCoverArtIds) return false
            val artistKey = item.artistDiversityKey
            if (artistKey != null && (artistCounts[artistKey] ?: 0) >= MAX_ALBUMS_PER_ARTIST) return false

            usedAlbumIds.add(item.album.id)
            if (coverKey != null) usedCoverArtIds.add(coverKey)
            if (artistKey != null) artistCounts[artistKey] = (artistCounts[artistKey] ?: 0) + 1
            picked.add(HomeShelfItem.Album(album = item.album, eyebrow = eyebrow))
            return true
        }

        fun pickUpTo(
            pool: List<ScoredCandidate>,
            maxCount: Int,
            eyebrowFor: (ScoredCandidate) -> String,
        ) {
            var added = 0
            for (item in pool) {
                if (added >= maxCount || picked.size >= targetCount) break
                if (tryPick(item, eyebrowFor(item))) added++
            }
        }

        // Bucket 1 (Slots 1-2): Top Rated / Favorite
        val topRatedAndFavoritePool = scored
            .filter { (it.isHighRated || it.isFavorite) && !it.isHeavilyDisliked }
            .sortedWith(
                compareByDescending<ScoredCandidate> { it.isHighRated }
                    .thenByDescending { it.jitteredScore }
                    .thenBy { it.album.id },
            )
        pickUpTo(topRatedAndFavoritePool, maxCount = 2) { item ->
            if (item.isHighRated) HomeShelfItem.EYEBROW_TOP_RATED else HomeShelfItem.EYEBROW_FAVORITE
        }

        // Bucket 2 (Slots 3-4): Heavy Rotation (preferring albums outside 24h & top-2 Recently Played)
        val heavyComparator = compareByDescending<ScoredCandidate> { heavyRotationRank(it) }
            .thenBy { it.album.id }
        val heavyBase = scored.filter {
            (it.totalPlays > 0L || it.raw.recent30dEffectivePlays > 0) && !it.isHeavilyDisliked
        }
        val heavyFresh = heavyBase
            .filter { !it.isRecentTop2 && it.raw.recent24hPlays == 0 }
            .sortedWith(heavyComparator)
        val heavyWarm = heavyBase
            .filter { !it.isRecentTop2 && it.raw.recent24hPlays > 0 }
            .sortedWith(heavyComparator)
        val heavyBeforeCount = picked.size
        pickUpTo(heavyFresh, maxCount = 2) { HomeShelfItem.EYEBROW_HEAVY_ROTATION }
        val heavyRemaining = 2 - (picked.size - heavyBeforeCount)
        if (heavyRemaining > 0) {
            pickUpTo(heavyWarm, maxCount = heavyRemaining) { HomeShelfItem.EYEBROW_HEAVY_ROTATION }
        }

        // Bucket 3 (Slot 5): Rediscover (high affinity, unplayed for > 30 days)
        val rediscoverPool = scored
            .filter { item ->
                val lastPlayed = item.lastPlayedAtEpochMs
                val idleMs = if (lastPlayed != null) nowMs - lastPlayed else -1L
                idleMs > REDISCOVER_MIN_IDLE_MS &&
                    (item.isHighRated || item.isFavorite || item.totalPlays >= 5L) &&
                    !item.isHeavilyDisliked
            }
            .sortedWith(
                compareByDescending<ScoredCandidate> { item ->
                    val idleDays = ((nowMs - (item.lastPlayedAtEpochMs ?: nowMs)) / DAY_MS.toDouble())
                        .coerceIn(30.0, REDISCOVER_BONUS_CAP_DAYS)
                    item.jitteredScore + 0.15 * ln(1.0 + idleDays / 30.0)
                }.thenBy { it.album.id },
            )
        pickUpTo(rediscoverPool, maxCount = 1) { HomeShelfItem.EYEBROW_REDISCOVER }

        // Bucket 4 (Slot 6): Newly Added (added within 14d and not overplayed)
        val newlyAddedPool = scored
            .filter { item ->
                val createdAt = item.album.createdAtEpochMs
                val ageMs = if (createdAt != null) nowMs - createdAt else -1L
                ageMs in 0L..NEWLY_ADDED_WINDOW_MS &&
                    !item.isRecentTop2 &&
                    item.raw.recent24hPlays < 5 &&
                    !item.isHeavilyDisliked
            }
            .sortedWith(
                compareByDescending<ScoredCandidate> { it.hasCover }
                    .thenByDescending { it.trackCount >= 2 }
                    .thenByDescending { it.album.createdAtEpochMs ?: Long.MIN_VALUE }
                    .thenByDescending { it.jitteredScore }
                    .thenBy { it.album.id },
            )
        pickUpTo(newlyAddedPool, maxCount = 1) { HomeShelfItem.EYEBROW_NEWLY_ADDED }

        // Bucket 5 (Slots 7-8): Genre / Artist Exploration (affinity-aligned, lower play count)
        val preferredGenres = HashMap<String, Double>()
        val preferredArtists = HashMap<String, Double>()
        for (item in scored) {
            val affinitySignal = item.isHighRated || item.isFavorite ||
                item.totalPlays >= 3L || item.raw.recent30dEffectivePlays >= 2
            if (!affinitySignal || item.isHeavilyDisliked) continue
            val weight = item.baseScore.coerceAtLeast(0.5)
            for (genre in item.normalizedGenres) {
                preferredGenres[genre] = (preferredGenres[genre] ?: 0.0) + weight
            }
            item.artistDiversityKey?.let { key ->
                preferredArtists[key] = (preferredArtists[key] ?: 0.0) + weight
            }
        }
        if (preferredGenres.isNotEmpty() || preferredArtists.isNotEmpty()) {
            val explorePool = scored
                .filter { item ->
                    !item.isHeavilyDisliked &&
                        item.totalPlays <= 3L &&
                        item.raw.recent24hPlays == 0 &&
                        (
                            item.normalizedGenres.any { it in preferredGenres } ||
                                (item.artistDiversityKey != null && item.artistDiversityKey in preferredArtists)
                            )
                }
                .sortedWith(
                    compareByDescending<ScoredCandidate> { item ->
                        val genreMatch = item.normalizedGenres.maxOfOrNull { preferredGenres[it] ?: 0.0 } ?: 0.0
                        val artistMatch = item.artistDiversityKey?.let { preferredArtists[it] } ?: 0.0
                        val matchScore = ln(1.0 + genreMatch) + 0.6 * ln(1.0 + artistMatch)
                        val quality = (if (item.hasCover) COVER_COMPLETENESS_BONUS else 0.0) +
                            (if (item.trackCount >= 2) MULTI_TRACK_COMPLETENESS_BONUS else 0.0)
                        (matchScore + quality) * (1.0 + JITTER_AMPLITUDE * item.jitterUnit)
                    }.thenBy { it.album.id },
                )
            pickUpTo(explorePool, maxCount = 2) { exploreEyebrowFor(it.album) }
        }

        // Cold-start / sparse fallback fill up to targetCount:
        // 1) Remaining starred albums -> 2) Newly added with cover -> 3) Deterministic daily sample
        if (picked.size < targetCount) {
            val remainingStarred = scored
                .filter { it.isFavorite && !it.isHeavilyDisliked }
                .sortedWith(compareByDescending<ScoredCandidate> { it.jitteredScore }.thenBy { it.album.id })
            pickUpTo(remainingStarred, maxCount = targetCount - picked.size) { HomeShelfItem.EYEBROW_FAVORITE }
        }
        if (picked.size < targetCount) {
            val coverNewest = scored
                .filter { it.hasCover && !it.isHeavilyDisliked }
                .sortedWith(
                    compareByDescending<ScoredCandidate> { it.jitteredScore }
                        .thenByDescending { it.album.createdAtEpochMs ?: Long.MIN_VALUE }
                        .thenByDescending { it.jitterUnit }
                        .thenBy { it.album.id },
                )
            pickUpTo(coverNewest, maxCount = targetCount - picked.size) { item ->
                fallbackEyebrowFor(item.album, nowMs)
            }
        }
        if (picked.size < targetCount) {
            val remainingAny = scored
                .sortedWith(
                    compareByDescending<ScoredCandidate> { !it.isHeavilyDisliked }
                        .thenByDescending { it.hasCover }
                        .thenByDescending { it.jitteredScore }
                        .thenByDescending { it.jitterUnit }
                        .thenBy { it.album.id },
                )
            pickUpTo(remainingAny, maxCount = targetCount - picked.size) { item ->
                fallbackEyebrowFor(item.album, nowMs)
            }
        }

        return picked.toImmutableList()
    }

    internal fun computeBaseScore(
        candidate: HomeTopPickAlbumCandidate,
        recentTopAlbumIds: Set<String> = emptySet(),
    ): Double = scoreCandidate(
        candidate = candidate,
        localDateEpochDay = 0L,
        refreshSeed = 0,
        recentTopAlbumIds = recentTopAlbumIds,
    ).baseScore

    private fun scoreCandidate(
        candidate: HomeTopPickAlbumCandidate,
        localDateEpochDay: Long,
        refreshSeed: Int,
        recentTopAlbumIds: Set<String>,
    ): ScoredCandidate {
        val album = candidate.album
        val trackCount = maxOf(album.songCount, candidate.trackedSongCount, 1)
        val totalPlays = maxOf(album.playCount, candidate.songPlayCountSum).coerceAtLeast(0L)

        val avgRating = if (candidate.ratedSongCount > 0) {
            candidate.ratingSum.toDouble() / candidate.ratedSongCount.toDouble()
        } else {
            0.0
        }
        val bayesianRatingScore = if (candidate.ratedSongCount > 0) {
            val smoothed = (candidate.ratingSum.toDouble() + BAYESIAN_PRIOR_COUNT * BAYESIAN_PRIOR_RATING) /
                (candidate.ratedSongCount.toDouble() + BAYESIAN_PRIOR_COUNT)
            ((smoothed - BAYESIAN_PRIOR_RATING) / (5.0 - BAYESIAN_PRIOR_RATING)).coerceIn(0.0, 1.0)
        } else {
            0.0
        }

        val albumStar = if (album.isStarred) 1.0 else 0.0
        val songStarRatio = (candidate.starredSongCount.toDouble() / trackCount.toDouble()).coerceIn(0.0, 1.0)
        val starScore = STAR_ALBUM_WEIGHT * albumStar + STAR_SONG_RATIO_WEIGHT * songStarRatio

        val lowDenom = maxOf(candidate.ratedSongCount, minOf(trackCount, 4)).coerceAtLeast(1)
        val lowRatio = if (candidate.lowRatedSongCount > 0) {
            (candidate.lowRatedSongCount.toDouble() / lowDenom.toDouble()).coerceIn(0.0, 1.0)
        } else {
            0.0
        }

        val isRecentTop2 = album.id in recentTopAlbumIds
        val recent24hFactor = if (candidate.recent24hPlays > 0) {
            (0.5 + 0.5 * ln(1.0 + candidate.recent24hPlays.toDouble())).coerceAtMost(2.0)
        } else {
            0.0
        }
        val cooldownPenalty = recent24hFactor + (if (isRecentTop2) RECENT_TOP2_COOLDOWN else 0.0)

        val normalizedCover = album.coverArtId?.trim()?.takeIf { it.isNotEmpty() }
        val hasCover = normalizedCover != null
        val completenessBoost = (if (hasCover) COVER_COMPLETENESS_BONUS else 0.0) +
            (if (trackCount >= 2) MULTI_TRACK_COMPLETENESS_BONUS else 0.0)

        val baseScore = W_RATE * bayesianRatingScore +
            W_STAR * starScore +
            W_PLAY * ln(1.0 + totalPlays.toDouble()) +
            W_RECENT_30D * ln(1.0 + candidate.recent30dEffectivePlays.coerceAtLeast(0).toDouble()) -
            W_LOW_RATING * lowRatio -
            W_COOLDOWN_24H * cooldownPenalty +
            completenessBoost

        val jitterUnit = deterministicJitterUnit(localDateEpochDay, refreshSeed, album.id)
        val jitteredScore = if (baseScore > 0.0) {
            baseScore * (1.0 + JITTER_AMPLITUDE * jitterUnit)
        } else {
            baseScore + JITTER_AMPLITUDE * jitterUnit
        }

        val artistKey = album.artistId?.trim()?.takeIf { it.isNotEmpty() }
            ?: album.displayArtist.trim().lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
        val normalizedGenres = album.genres
            .asSequence()
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()

        return ScoredCandidate(
            raw = candidate,
            trackCount = trackCount,
            totalPlays = totalPlays,
            avgRating = avgRating,
            bayesianRatingScore = bayesianRatingScore,
            starScore = starScore,
            lowRatio = lowRatio,
            cooldownPenalty = cooldownPenalty,
            baseScore = baseScore,
            jitterUnit = jitterUnit,
            jitteredScore = jitteredScore,
            hasCover = hasCover,
            normalizedCoverArtId = normalizedCover,
            artistDiversityKey = artistKey,
            normalizedGenres = normalizedGenres,
            isRecentTop2 = isRecentTop2,
        )
    }

    private fun heavyRotationRank(item: ScoredCandidate): Double {
        val rawPlayHeat = W_PLAY * ln(1.0 + item.totalPlays.toDouble()) +
            W_RECENT_30D * ln(1.0 + item.raw.recent30dEffectivePlays.coerceAtLeast(0).toDouble()) +
            0.35 * item.baseScore.coerceAtLeast(0.0) -
            W_COOLDOWN_24H * item.cooldownPenalty
        return if (rawPlayHeat > 0.0) {
            rawPlayHeat * (1.0 + JITTER_AMPLITUDE * item.jitterUnit)
        } else {
            rawPlayHeat + JITTER_AMPLITUDE * item.jitterUnit
        }
    }

    private fun exploreEyebrowFor(album: Album): String =
        album.primaryGenre?.trim()?.takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT)
            ?: HomeShelfItem.EYEBROW_DISCOVER

    private fun fallbackEyebrowFor(album: Album, nowMs: Long): String {
        val createdAt = album.createdAtEpochMs
        if (createdAt != null && (nowMs - createdAt) in 0L..NEWLY_ADDED_WINDOW_MS) {
            return HomeShelfItem.EYEBROW_NEWLY_ADDED
        }
        return exploreEyebrowFor(album)
    }

    /**
     * Deterministic SplitMix64 hash mapping `(localDateEpochDay, refreshSeed, albumId)` to `[-1.0, 1.0]`.
     */
    internal fun deterministicJitterUnit(
        localDateEpochDay: Long,
        refreshSeed: Int,
        albumId: String,
    ): Double {
        var h = localDateEpochDay * -0x61c8864680b583ebL
        h = h xor (refreshSeed.toLong() * -0x3c5a37a36834ced9L)
        for (i in albumId.indices) {
            h = (h xor albumId[i].code.toLong()) * -0x61c8864680b583ebL
            h = h xor (h ushr 31)
        }
        // SplitMix64 finalizer
        h += -0x61c8864680b583ebL
        h = (h xor (h ushr 30)) * -0x40a7b892e31b1a47L
        h = (h xor (h ushr 27)) * -0x6b2fb644ecceee15L
        h = h xor (h ushr 31)
        // Map top 53 bits uniformly into [-1.0, 1.0]
        val normalized = (h ushr 11).toDouble() / (1L shl 53).toDouble()
        return normalized * 2.0 - 1.0
    }
}
