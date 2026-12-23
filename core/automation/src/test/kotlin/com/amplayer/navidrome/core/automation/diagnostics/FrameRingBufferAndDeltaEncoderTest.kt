package com.amplayer.navidrome.core.automation.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.encodeToString

class FrameRingBufferAndDeltaEncoderTest {

    @Test
    fun `delta encoder emits keyframe first then only changed fields and periodic keyframe every 60 frames`() {
        val t0Mono = 1_000_000_000L
        val ring = DiagnosticsFrameRingBuffer(capacity = 256)
        val overlayKey = ring.registerMetricKey("library.title.overlay.alpha")
        val inlineKey = ring.registerMetricKey("library.title.inline.alpha")
        val scrollKey = ring.registerMetricKey("library.scroll.y")

        val encoder = DiagnosticsFrameDeltaEncoder(t0MonoNanos = t0Mono, keyframeInterval = 60)
        val records = mutableListOf<DiagnosticsFrameDeltaRecord>()

        for (frame in 0 until 62) {
            val mono = t0Mono + frame * 16_000_000L
            assertTrue(ring.beginFrame(monoNanos = mono, stepIndex = 1, frameDurationMs = 8.3f, janky = false))
            ring.putMetric(overlayKey, 1.0f)
            ring.putMetric(inlineKey, if (frame == 1) 0.25f else 0.0f)
            ring.putMetric(scrollKey, frame.toFloat())
            ring.commitFrame()
        }

        ring.drainAll(encoder) { records += it }

        assertEquals(62, records.size)
        // Frame 0: initial keyframe carries all 3 keys.
        assertTrue(records[0].keyframe)
        assertFalse(records[0].gap)
        assertEquals(3, records[0].changed.size)
        assertEquals(1.0f, records[0].changed["library.title.overlay.alpha"])

        // Frame 1: overlay unchanged -> omitted; inline & scroll changed -> emitted.
        assertFalse(records[1].keyframe)
        assertFalse("library.title.overlay.alpha" in records[1].changed)
        assertEquals(0.25f, records[1].changed["library.title.inline.alpha"])
        assertEquals(1.0f, records[1].changed["library.scroll.y"])

        // Frame 2: inline returned to 0.0, scroll changed; overlay still omitted.
        assertFalse(records[2].keyframe)
        assertFalse("library.title.overlay.alpha" in records[2].changed)
        assertEquals(0.0f, records[2].changed["library.title.inline.alpha"])

        // Frame 3: only scroll changed.
        assertEquals(setOf("library.scroll.y"), records[3].changed.keys)

        // Frame 60: periodic self-healing keyframe emits all 3 metrics again.
        assertTrue(records[60].keyframe)
        assertEquals(
            setOf("library.title.overlay.alpha", "library.title.inline.alpha", "library.scroll.y"),
            records[60].changed.keys,
        )
        // Frame 61: back to delta mode.
        assertFalse(records[61].keyframe)
        assertEquals(setOf("library.scroll.y"), records[61].changed.keys)
    }

    @Test
    fun `ring overflow emits explicit gap record and immediately recovers with keyframe`() {
        val t0Mono = 5_000_000_000L
        val ring = DiagnosticsFrameRingBuffer(capacity = 4)
        val alphaKey = ring.registerMetricKey("library.title.overlay.alpha")
        val scrollKey = ring.registerMetricKey("library.scroll.y")
        val encoder = DiagnosticsFrameDeltaEncoder(t0MonoNanos = t0Mono, keyframeInterval = 60)

        // Push 2 frames and drain normally.
        for (i in 0 until 2) {
            ring.pushFrame(
                monoNanos = t0Mono + i * 10_000_000L,
                keyIds = intArrayOf(alphaKey, scrollKey),
                values = floatArrayOf(1.0f, i * 10f),
            )
        }
        val firstBatch = mutableListOf<DiagnosticsFrameDeltaRecord>()
        ring.drainAll(encoder) { firstBatch += it }
        assertEquals(2, firstBatch.size)
        assertTrue(firstBatch[0].keyframe)
        assertFalse(firstBatch[1].keyframe)

        // Push 7 frames without draining into a 4-slot ring -> 3 frames dropped.
        for (i in 2 until 9) {
            ring.pushFrame(
                monoNanos = t0Mono + i * 10_000_000L,
                keyIds = intArrayOf(alphaKey, scrollKey),
                values = floatArrayOf(1.0f, i * 10f),
            )
        }
        assertEquals(3, ring.totalDroppedFrames())

        val secondBatch = mutableListOf<DiagnosticsFrameDeltaRecord>()
        ring.drainAll(encoder) { secondBatch += it }

        // 1 gap record + 4 surviving frames.
        assertEquals(5, secondBatch.size)
        val gapRecord = secondBatch[0]
        assertTrue(gapRecord.gap)
        assertEquals(3, gapRecord.droppedFrames)

        val encodedGap = DiagnosticsStreamJson.encodeToString(gapRecord)
        assertTrue(encodedGap.contains("\"gap\":true"))
        assertTrue(encodedGap.contains("\"droppedFrames\":3"))

        // First surviving frame immediately after gap MUST be a self-healing keyframe with full state.
        val recovered = secondBatch[1]
        assertFalse(recovered.gap)
        assertTrue(recovered.keyframe)
        assertEquals(1.0f, recovered.changed["library.title.overlay.alpha"])
        assertEquals(50f, recovered.changed["library.scroll.y"])

        // Next frame after recovery returns to delta-only.
        assertFalse(secondBatch[2].keyframe)
        assertEquals(setOf("library.scroll.y"), secondBatch[2].changed.keys)
    }

    @Test
    fun `clock anchor samples bracketed timestamps and detects NTP wall clock jump`() {
        var mono = 10_000_000_000L
        var boot = 20_000_000_000L
        var wall = 1_700_000_000_000L

        val source = object : DiagnosticsClockSource {
            override fun monoNanos(): Long {
                val value = mono
                mono += 100L
                return value
            }

            override fun bootNanos(): Long = boot
            override fun wallEpochMs(): Long = wall
        }

        val anchor = DiagnosticsClockAnchor.capture(source)
        assertEquals(1_700_000_000_000L, anchor.t0WallEpochMs)

        // Advance monotonic by 500ms, but jump wall clock forward by 5,500ms (+5s NTP jump).
        mono += 500_000_000L
        boot += 500_000_000L
        wall += 5_500L

        val finished = anchor.finish(jumpThresholdMs = 1_000L)
        assertTrue(finished.wallClockJumped)
        assertEquals(5_000L, finished.wallClockJumpMs)
    }
}
