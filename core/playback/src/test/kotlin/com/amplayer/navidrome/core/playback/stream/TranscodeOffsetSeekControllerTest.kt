package com.amplayer.navidrome.core.playback.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscodeOffsetSeekControllerTest {

    @Test fun rapidRemoteSeeksKeepOnlyLastTargetAndTrackChangeCancelsIt() = kotlinx.coroutines.test.runTest {
        val controller = TranscodeOffsetSeekController()
        val applied = mutableListOf<Int>()
        repeat(4) { target -> controller.scheduleRemoteSeek(this) { applied.add(target) } }
        kotlinx.coroutines.delay(151)
        assertEquals(listOf(3), applied)
        controller.scheduleRemoteSeek(this) { applied.add(4) }
        controller.onTrackChanged("next")
        kotlinx.coroutines.delay(151)
        assertEquals(listOf(3), applied)
    }

    @Test
    fun transcodedSeekBeyondBufferedRange_plansServerTimeOffsetAndBypassesCache() {
        val controller = TranscodeOffsetSeekController()
        controller.onTrackChanged("q-1")

        val plan = controller.planSeek(
            targetMs = 95_600L,
            bufferedPositionMs = 20_000L,
            totalDurationMs = 240_000L,
            isTranscodedStream = true,
            supportsTranscodeOffset = true,
        )

        assertTrue(plan is TranscodeSeekPlan.ServerTranscodeOffsetSeek)
        val serverPlan = plan as TranscodeSeekPlan.ServerTranscodeOffsetSeek
        assertEquals(95, serverPlan.timeOffsetSec)
        assertEquals(95_000L, serverPlan.newBaseOffsetMs)
        assertTrue(serverPlan.bypassCache)

        controller.commitServerOffsetSeek(serverPlan.newBaseOffsetMs)
        assertEquals(95_000L, controller.seekBaseOffsetMs)
        // Effective progress = seekBaseOffsetMs + playerPositionMs
        assertEquals(107_500L, controller.resolveEffectivePositionMs(12_500L, 240_000L))
        // Clamped to totalDurationMs
        assertEquals(240_000L, controller.resolveEffectivePositionMs(200_000L, 240_000L))
    }

    @Test
    fun seekingBackToZeroFromOffset_rebuildsAtOffsetZeroWithoutCacheBypass() {
        val controller = TranscodeOffsetSeekController()
        controller.onTrackChanged("q-1")
        controller.commitServerOffsetSeek(60_000L)

        val plan = controller.planSeek(
            targetMs = 0L,
            bufferedPositionMs = 15_000L,
            totalDurationMs = 200_000L,
            isTranscodedStream = true,
            supportsTranscodeOffset = true,
        )

        val serverPlan = plan as TranscodeSeekPlan.ServerTranscodeOffsetSeek
        assertEquals(0, serverPlan.timeOffsetSec)
        assertEquals(0L, serverPlan.newBaseOffsetMs)
        assertFalse(serverPlan.bypassCache)
    }

    @Test
    fun trackChange_resetsSeekBaseOffsetToZero() {
        val controller = TranscodeOffsetSeekController()
        controller.onTrackChanged("q-1")
        controller.commitServerOffsetSeek(120_000L)
        assertEquals(120_000L, controller.seekBaseOffsetMs)

        controller.onTrackChanged("q-2")
        assertEquals(0L, controller.seekBaseOffsetMs)
        assertEquals(5_000L, controller.resolveEffectivePositionMs(5_000L, 180_000L))
    }

    @Test
    fun seekWithinBufferedWindowOrRawStream_usesLocalPlayerSeek() {
        val controller = TranscodeOffsetSeekController()
        controller.onTrackChanged("q-1")
        controller.commitServerOffsetSeek(30_000L)

        // Buffered covers [30_000 .. 55_000], seeking to 42_000 stays local at playerPos 12_000.
        val bufferedPlan = controller.planSeek(
            targetMs = 42_000L,
            bufferedPositionMs = 25_000L,
            totalDurationMs = 180_000L,
            isTranscodedStream = true,
            supportsTranscodeOffset = true,
        )
        assertEquals(TranscodeSeekPlan.LocalPlayerSeek(12_000L), bufferedPlan)

        // Original raw stream always seeks locally regardless of buffer.
        controller.onTrackChanged("q-raw")
        val rawPlan = controller.planSeek(
            targetMs = 150_000L,
            bufferedPositionMs = 5_000L,
            totalDurationMs = 180_000L,
            isTranscodedStream = false,
            supportsTranscodeOffset = true,
        )
        assertEquals(TranscodeSeekPlan.LocalPlayerSeek(150_000L), rawPlan)
    }

    @Test
    fun bufferedButUnseekableTranscodeRequiresServerOffsetWhenOnline() {
        val controller = TranscodeOffsetSeekController()
        controller.onTrackChanged("entry")
        val remote = controller.planSeek(8_500, 20_000, 60_000, true, true, isPlayerSeekable = false)
        assertEquals(TranscodeSeekPlan.ServerTranscodeOffsetSeek(8, 8_000, true), remote)
        val offline = controller.planSeek(8_500, 20_000, 60_000, true, false, isPlayerSeekable = false)
        assertEquals(TranscodeSeekPlan.LocalPlayerSeek(8_500), offline)
    }

    @Test
    fun legacyServerWithoutTranscodeOffset_fallsBackToEstimateContentLengthAndLocalSeek() {
        val controller = TranscodeOffsetSeekController()
        controller.onTrackChanged("q-legacy")

        assertTrue(
            TranscodeOffsetSeekController.shouldEstimateContentLength(
                isTranscodedStream = true,
                supportsTranscodeOffset = false,
            ),
        )
        assertFalse(
            TranscodeOffsetSeekController.shouldEstimateContentLength(
                isTranscodedStream = true,
                supportsTranscodeOffset = true,
            ),
        )
        assertTrue(TranscodeOffsetSeekController.shouldBypassCache(30))
        assertFalse(TranscodeOffsetSeekController.shouldBypassCache(0))
        assertFalse(TranscodeOffsetSeekController.shouldBypassCache(null))

        val plan = controller.planSeek(
            targetMs = 90_000L,
            bufferedPositionMs = 10_000L,
            totalDurationMs = 200_000L,
            isTranscodedStream = true,
            supportsTranscodeOffset = false,
        )
        assertEquals(TranscodeSeekPlan.LocalPlayerSeek(90_000L), plan)
    }
}
