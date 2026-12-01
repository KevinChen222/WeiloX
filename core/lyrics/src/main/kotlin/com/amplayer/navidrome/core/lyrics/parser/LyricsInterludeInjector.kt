package com.amplayer.navidrome.core.lyrics.parser

import com.amplayer.navidrome.core.lyrics.LyricsModuleContract
import com.amplayer.navidrome.core.model.LyricLine
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/**
 * Pure-function preprocessor that automatically inserts interlude (`isInterlude == true`)
 * nodes for Apple Music's breathing three-dot indicator:
 * - Intro silence before the first lyric line >= [introThresholdMs] (default `5000ms`).
 * - Silence gap between consecutive lyric lines >= [gapThresholdMs] (default `6000ms`).
 */
object LyricsInterludeInjector {

    fun inject(
        lines: List<LyricLine>,
        introThresholdMs: Long = LyricsModuleContract.INTERLUDE_THRESHOLD_MS,
        gapThresholdMs: Long = LyricsModuleContract.INTERLUDE_GAP_THRESHOLD_MS,
    ): ImmutableList<LyricLine> {
        if (lines.isEmpty()) return persistentListOf()

        val sorted = lines.sortedBy { it.startTimeMs }
        val result = ArrayList<LyricLine>(sorted.size + 4)

        val firstNonInterlude = sorted.firstOrNull { !it.isInterlude } ?: return sorted.toImmutableList()
        val hasLeadingInterlude = sorted.first().isInterlude

        if (!hasLeadingInterlude && firstNonInterlude.startTimeMs >= introThresholdMs) {
            result.add(
                LyricLine(
                    startTimeMs = 0L,
                    endTimeMs = firstNonInterlude.startTimeMs,
                    text = "",
                    voiceAgent = firstNonInterlude.voiceAgent,
                ),
            )
        }

        for (i in sorted.indices) {
            val current = sorted[i]
            // Avoid duplicate consecutive interludes
            if (current.isInterlude && result.lastOrNull()?.isInterlude == true) continue
            result.add(current)

            val next = sorted.getOrNull(i + 1) ?: continue
            if (current.isInterlude || next.isInterlude) continue

            val prevEndMs = resolveLineEndMs(current) ?: continue
            val gapMs = next.startTimeMs - prevEndMs
            if (gapMs >= gapThresholdMs && prevEndMs >= 0L) {
                result.add(
                    LyricLine(
                        startTimeMs = prevEndMs,
                        endTimeMs = next.startTimeMs,
                        text = "",
                        voiceAgent = next.voiceAgent,
                    ),
                )
            }
        }

        return result.toImmutableList()
    }

    private fun resolveLineEndMs(line: LyricLine): Long? {
        val wordEnd = line.words.lastOrNull()?.endTimeMs
        val bgEnd = line.backgroundLines.maxOfOrNull { it.endTimeMs ?: it.startTimeMs }
        return listOfNotNull(line.endTimeMs, wordEnd, bgEnd).maxOrNull()
    }
}
