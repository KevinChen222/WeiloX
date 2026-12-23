package com.amplayer.navidrome.core.automation.diagnostics

import android.os.SystemClock
import kotlin.math.abs

/**
 * Provides monotonic, boot-time, and wall-clock readings for [DiagnosticsClockAnchor].
 */
interface DiagnosticsClockSource {
    fun monoNanos(): Long
    fun bootNanos(): Long
    fun wallEpochMs(): Long

    companion object {
        val SystemDefault: DiagnosticsClockSource = object : DiagnosticsClockSource {
            override fun monoNanos(): Long = System.nanoTime()
            override fun bootNanos(): Long = SystemClock.elapsedRealtimeNanos()
            override fun wallEpochMs(): Long = System.currentTimeMillis()
        }
    }
}

/**
 * Anchors a diagnostics session across monotonic, boot-time, and wall clocks via bracketed
 * sampling and detects NTP or manual wall-clock jumps on completion.
 */
class DiagnosticsClockAnchor private constructor(
    val t0MonoNanos: Long,
    val t0BootNanos: Long,
    val t0WallEpochMs: Long,
    private val clockSource: DiagnosticsClockSource,
) {
    fun relativeMs(monoNanos: Long = clockSource.monoNanos()): Long =
        (monoNanos - t0MonoNanos) / NANOS_PER_MILLISECOND

    fun finish(
        jumpThresholdMs: Long = DEFAULT_WALL_CLOCK_JUMP_THRESHOLD_MS,
    ): DiagnosticsClockAnchorDto {
        val endSample = sampleBracketed(clockSource)
        val expectedWallDeltaMs = (endSample.monoNanos - t0MonoNanos) / NANOS_PER_MILLISECOND
        val actualWallDeltaMs = endSample.wallEpochMs - t0WallEpochMs
        val jumpMs = actualWallDeltaMs - expectedWallDeltaMs
        return DiagnosticsClockAnchorDto(
            t0MonoNanos = t0MonoNanos,
            t0BootNanos = t0BootNanos,
            t0WallEpochMs = t0WallEpochMs,
            wallClockJumpMs = jumpMs,
            wallClockJumped = abs(jumpMs) >= jumpThresholdMs,
        )
    }

    fun toStartDto(): DiagnosticsClockAnchorDto = DiagnosticsClockAnchorDto(
        t0MonoNanos = t0MonoNanos,
        t0BootNanos = t0BootNanos,
        t0WallEpochMs = t0WallEpochMs,
    )

    private data class BracketSample(
        val monoNanos: Long,
        val bootNanos: Long,
        val wallEpochMs: Long,
        val bracketWidthNanos: Long,
    )

    companion object {
        const val NANOS_PER_MILLISECOND: Long = 1_000_000L
        const val DEFAULT_BRACKET_SAMPLES: Int = 3
        const val DEFAULT_WALL_CLOCK_JUMP_THRESHOLD_MS: Long = 1_000L

        fun capture(
            clockSource: DiagnosticsClockSource = DiagnosticsClockSource.SystemDefault,
            samples: Int = DEFAULT_BRACKET_SAMPLES,
        ): DiagnosticsClockAnchor {
            val best = sampleBracketed(clockSource, samples.coerceAtLeast(1))
            return DiagnosticsClockAnchor(
                t0MonoNanos = best.monoNanos,
                t0BootNanos = best.bootNanos,
                t0WallEpochMs = best.wallEpochMs,
                clockSource = clockSource,
            )
        }

        private fun sampleBracketed(
            clockSource: DiagnosticsClockSource,
            samples: Int = DEFAULT_BRACKET_SAMPLES,
        ): BracketSample {
            var best: BracketSample? = null
            repeat(samples.coerceAtLeast(1)) {
                val beforeMono = clockSource.monoNanos()
                val boot = clockSource.bootNanos()
                val wall = clockSource.wallEpochMs()
                val afterMono = clockSource.monoNanos()
                val width = (afterMono - beforeMono).coerceAtLeast(0L)
                val midMono = beforeMono + (width / 2L)
                val candidate = BracketSample(
                    monoNanos = midMono,
                    bootNanos = boot,
                    wallEpochMs = wall,
                    bracketWidthNanos = width,
                )
                if (best == null || candidate.bracketWidthNanos < best!!.bracketWidthNanos) {
                    best = candidate
                }
            }
            return requireNotNull(best)
        }
    }
}
