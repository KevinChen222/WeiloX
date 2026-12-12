package com.amplayer.navidrome.core.recommendations

import kotlin.math.abs

internal enum class Lane {
    FAMILIAR,
    ADJACENT,
    EXPLORE,
}

internal data class SelectedSlot(
    val candidate: Candidate,
    val lane: Lane,
)

/**
 * Pure JVM deterministic 24-track lane allocation and diversity selector for
 * [DailyRecommendationRanker]. Enforces explore/familiar/adjacent quotas, per-artist/album/genre
 * caps, BPM transition smoothing, and progressive constraint relaxation.
 */
internal object SlotDiversificationSelector {
    private const val BPM_TRANSITION_WINDOW = 15

    private enum class ConstraintLevel {
        STRICT,
        WITHOUT_GENRE,
        WITHOUT_ALBUM_AND_ARTIST,
        WITHOUT_ADJACENCY,
    }

    private class SelectionState(
        val slots: Array<SelectedSlot?> = arrayOfNulls(DailyRecommendationRanker.MAX_RESULTS),
        val selectedIds: MutableSet<String> = mutableSetOf(),
        val artistCounts: MutableMap<String, Int> = mutableMapOf(),
        val albumCounts: MutableMap<String, Int> = mutableMapOf(),
        val genreCounts: MutableMap<String, Int> = mutableMapOf(),
    )

    // Discovery slots lead the slate; familiar and same-style slots alternate after them.
    private val schedule = buildList {
        repeat(6) { add(Lane.EXPLORE) }
        repeat(8) {
            add(Lane.FAMILIAR)
            add(Lane.ADJACENT)
        }
        repeat(2) { add(Lane.FAMILIAR) }
    }

    fun select(candidates: List<Candidate>, weights: DailyRecommendationWeights): List<SelectedSlot> {
        val primary = candidates.filterNot { it.inCooldown }
        val cooldown = candidates.filter { it.inCooldown }
        val state = SelectionState()

        if (primary.isNotEmpty()) {
            selectFromPool(primary, state, weights, reserveLanes = true)
        }
        if (cooldown.isNotEmpty() && state.selectedIds.size < DailyRecommendationRanker.MAX_RESULTS) {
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
        val targetSelected = minOf(DailyRecommendationRanker.MAX_RESULTS, state.selectedIds.size + pool.size)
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
        val nextSlot = (slot + 1 until DailyRecommendationRanker.MAX_RESULTS).firstNotNullOfOrNull { state.slots[it] }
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

        val prevBpm = prevSlot?.candidate?.song?.bpm?.takeIf {
            it in DailyRecommendationRanker.BPM_MIN..DailyRecommendationRanker.BPM_MAX
        }
        val candidate = if (prevBpm == null || eligible.size == 1) {
            top
        } else {
            eligible
                .filter { top.score - it.score <= weights.bpmTransitionScoreGap }
                .maxWith(
                    compareBy<Candidate> { it.score + bpmTransitionBonus(prevBpm, it.song.bpm, weights) }
                        .thenComparing(CandidateScorer.candidateOrder.reversed()),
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
        val valid = candidateBpm?.takeIf {
            it in DailyRecommendationRanker.BPM_MIN..DailyRecommendationRanker.BPM_MAX
        } ?: return 0.0
        val diff = abs(valid - prevBpm)
        if (diff > BPM_TRANSITION_WINDOW) return 0.0
        return weights.bpmTransitionBonusMax * (1.0 - diff.toDouble() / (BPM_TRANSITION_WINDOW * 2.0))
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
}
