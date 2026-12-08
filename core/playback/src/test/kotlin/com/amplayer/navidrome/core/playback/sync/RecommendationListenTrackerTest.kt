package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.model.ServerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationListenTrackerTest {
    @Test
    fun capsByElapsedAndUsesPreviousSpeed() {
        val h = Harness(durationMs = 20_000L)
        h.sample(0, speed = 2f)
        // No elapsed time, even though the reported position advanced.
        h.sample(8_000, speed = 2f)
        h.elapsed += 4_000
        h.sample(24_000, speed = 0.5f) // 16s / 2, capped at 4s
        h.elapsed += 20_000
        h.sample(26_000, speed = 0.5f) // 2s / 0.5 = 4s
        assertTrue(h.results.isEmpty())
        h.elapsed += 2_000
        h.wall += 90_000 // Clock changes do not enter elapsed math or change the start timestamp.
        h.sample(27_000, speed = 0.5f)
        assertEquals(10_000L, h.results.single().heardMs)
        assertEquals(100L, h.results.single().occurredAtMs)
        assertFalse(h.results.single().earlySkip)
    }

    @Test
    fun seekRestoreAndRebuildOnlyRebaseWhilePauseAndBufferingDoNotAccumulate() {
        val h = Harness(durationMs = 20_000L)
        h.sample(60_000, rebase = true) // restored position is not already heard
        h.elapsed += 2_000
        h.tracker.discontinuity(62_000, 110_000) // only the 2s before seek
        h.elapsed += 20_000
        h.sample(111_000, playing = false) // 1s before buffering/pause
        h.elapsed += 30_000
        h.sample(120_000, playing = false)
        h.tracker.discontinuity(120_000, 20_000) // a paused seek
        h.sample(20_000)
        h.elapsed += 3_000
        h.tracker.pause(23_000) // source rebuild or detach
        h.elapsed += 50_000
        h.sample(80_000, rebase = true)
        h.elapsed += 3_999
        h.sample(83_999)
        assertTrue(h.results.isEmpty())
        h.elapsed++
        h.sample(84_000)
        assertEquals(10_000L, h.results.single().heardMs)
    }

    @Test
    fun qualifiesAtThresholdExactlyOnceAndSameSongRepeatGetsNewEvent() {
        val h = Harness(durationMs = 1_500L)
        h.sample(0)
        h.elapsed += 999
        h.sample(999)
        assertTrue(h.results.isEmpty())
        h.elapsed++
        h.tracker.discontinuity(1_000, 0) // old round's tail, not a forward seek
        h.tracker.finish()
        h.tracker.select(serverA, "same-song", h.durationMs)
        h.sample(0)
        h.elapsed += 1_000
        h.sample(1_000)
        h.elapsed += 1_000
        h.sample(1_500)
        h.tracker.finish(1_500, userSkip = true)
        assertEquals(listOf(1_000L, 1_000L), h.results.map { it.heardMs })
        assertTrue(h.results.none { it.earlySkip })
        assertNotEquals(h.results[0].eventId, h.results[1].eventId)
    }

    @Test
    fun unknownAndLongDurationQualifyAt30Seconds() {
        for (duration in listOf(0L, 180_000L)) {
            val h = Harness(duration)
            h.sample(0)
            h.elapsed = 29_999
            h.sample(29_999)
            assertTrue(h.results.isEmpty())
            h.elapsed++
            h.tracker.finish(30_000, userSkip = false)
            assertEquals(30_000L, h.results.single().heardMs)
            assertFalse(h.results.single().earlySkip)
            assertEquals(RecommendationListenResult.OUTCOME_QUALIFIED, h.results.single().outcome)
        }
    }

    @Test
    fun earlySkipRequiresExplicitDepartureAndStrictWindow() {
        fun earlySkipCount(heardMs: Long, durationMs: Long, userSkip: Boolean = true): Int {
            val h = Harness(durationMs)
            h.sample(0)
            h.elapsed = heardMs
            h.tracker.finish(heardMs, userSkip)
            return h.results.count { it.earlySkip }
        }
        assertEquals(0, earlySkipCount(999, 0))
        assertEquals(1, earlySkipCount(1_000, 0))
        assertEquals(1, earlySkipCount(14_999, 0))
        assertEquals(0, earlySkipCount(15_000, 0))
        assertEquals(0, earlySkipCount(15_000, 180_000))
        assertEquals(1, earlySkipCount(3_999, 20_000))
        assertEquals(0, earlySkipCount(4_000, 20_000))
        assertEquals(0, earlySkipCount(2_000, 20_000, userSkip = false))
    }

    @Test
    fun upgradesQualifiedToCompletedWithSameEventIdAt85Percent() {
        val h = Harness(durationMs = 180_000L)
        h.sample(0)
        h.elapsed = 30_000
        h.sample(30_000)
        assertEquals(1, h.results.size)
        assertEquals(RecommendationListenResult.OUTCOME_QUALIFIED, h.results[0].outcome)

        h.elapsed = 152_999
        h.sample(152_999)
        assertEquals(1, h.results.size)

        h.elapsed = 153_000 // 85% of 180s
        h.sample(153_000)
        assertEquals(2, h.results.size)
        assertEquals(RecommendationListenResult.OUTCOME_COMPLETED, h.results[1].outcome)
        assertEquals(h.results[0].eventId, h.results[1].eventId)
        assertEquals(153_000L, h.results[1].heardMs)
        assertFalse(h.results[1].earlySkip)

        // Further playback or skip after COMPLETED does not emit again.
        h.elapsed = 175_000
        h.sample(175_000)
        h.tracker.finish(175_000, userSkip = true)
        assertEquals(2, h.results.size)
    }

    @Test
    fun midAbandonFiresOnManualSkipBetweenSkipLimitAndHalfDuration() {
        // Before 30s qualified threshold (20s of 180s)
        val preQualified = Harness(durationMs = 180_000L)
        preQualified.sample(0)
        preQualified.elapsed = 20_000
        preQualified.tracker.finish(20_000, userSkip = true)
        assertEquals(1, preQualified.results.size)
        assertEquals(RecommendationListenResult.OUTCOME_MID_ABANDON, preQualified.results.single().outcome)
        assertFalse(preQualified.results.single().earlySkip)

        // After 30s qualified emit, manual skip before 50% (45s of 180s) reclassifies same eventId as MID_ABANDON
        val postQualified = Harness(durationMs = 180_000L)
        postQualified.sample(0)
        postQualified.elapsed = 30_000
        postQualified.sample(30_000)
        postQualified.elapsed = 45_000
        postQualified.tracker.finish(45_000, userSkip = true)
        assertEquals(2, postQualified.results.size)
        assertEquals(RecommendationListenResult.OUTCOME_QUALIFIED, postQualified.results[0].outcome)
        assertEquals(RecommendationListenResult.OUTCOME_MID_ABANDON, postQualified.results[1].outcome)
        assertEquals(postQualified.results[0].eventId, postQualified.results[1].eventId)

        // Manual skip at >= 50% (90s of 180s) keeps QUALIFIED and does not emit MID_ABANDON
        val pastHalf = Harness(durationMs = 180_000L)
        pastHalf.sample(0)
        pastHalf.elapsed = 30_000
        pastHalf.sample(30_000)
        pastHalf.elapsed = 90_000
        pastHalf.tracker.finish(90_000, userSkip = true)
        assertEquals(1, pastHalf.results.size)
        assertEquals(RecommendationListenResult.OUTCOME_QUALIFIED, pastHalf.results.single().outcome)

        // Non-skip departure in mid-window does not emit MID_ABANDON
        val nonSkip = Harness(durationMs = 180_000L)
        nonSkip.sample(0)
        nonSkip.elapsed = 20_000
        nonSkip.tracker.finish(20_000, userSkip = false)
        assertTrue(nonSkip.results.isEmpty())
    }

    @Test
    fun replayEmitsOutcomeWhenHeardAtLeastTenSeconds() {
        val h = Harness(durationMs = 180_000L)
        h.sample(0)
        h.elapsed = 30_000
        h.sample(30_000)
        h.elapsed = 160_000
        h.sample(160_000)
        h.tracker.finish(180_000, replay = true)
        assertEquals(
            listOf(
                RecommendationListenResult.OUTCOME_QUALIFIED,
                RecommendationListenResult.OUTCOME_COMPLETED,
                RecommendationListenResult.OUTCOME_REPLAY,
            ),
            h.results.map { it.outcome },
        )
        assertEquals(1, h.results.map { it.eventId }.distinct().size)

        // Short loop under 10s does not emit REPLAY
        val tooShort = Harness(durationMs = 180_000L)
        tooShort.sample(0)
        tooShort.elapsed = 9_999
        tooShort.tracker.finish(9_999, replay = true)
        assertTrue(tooShort.results.isEmpty())
    }

    @Test
    fun sameSongIdAcrossSourcesNeverSharesProgressOrIdentity() {
        val h = Harness(durationMs = 20_000L)
        h.sample(0)
        h.elapsed += 8_000
        h.sample(8_000)
        h.tracker.select(serverB, "same-song", h.durationMs)
        h.sample(0)
        h.elapsed += 2_000
        h.tracker.finish(2_000, userSkip = true)
        val result = h.results.single()
        assertEquals(serverB, result.serverId)
        assertEquals("same-song", result.songId)
        assertEquals(2_000L, result.heardMs)
        assertTrue(result.earlySkip)
    }

    private class Harness(val durationMs: Long) {
        var elapsed = 0L
        var wall = 100L
        val results = mutableListOf<RecommendationListenResult>()
        val tracker = RecommendationListenTracker({ elapsed }, { wall }) { results += it }
            .also { it.select(serverA, "same-song", durationMs) }

        fun sample(positionMs: Long, speed: Float = 1f, playing: Boolean = true, rebase: Boolean = false) =
            tracker.sample(positionMs, playing, durationMs, speed, rebase)
    }

    private companion object {
        val serverA = ServerId("a")
        val serverB = ServerId("b")
    }
}
