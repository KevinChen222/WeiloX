package com.amplayer.navidrome.core.lyrics.parser

import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricWord
import kotlin.math.roundToLong

/**
 * Shared timestamp parsing and normalization utilities for TTML, ELRC, and LRC parsers.
 */
internal object LyricsTimestampUtil {

    private val CLOCK_REGEX = Regex("""^(?:(\d+):)?(\d{1,2}):(\d{1,2})(?:[.:](\d{1,4}))?$""")
    private val METRIC_REGEX = Regex("""^(\d+(?:\.\d+)?)\s*(h|m|s|ms)$""", RegexOption.IGNORE_CASE)

    /**
     * Parses a TTML clock or offset time expression (`00:01:23.450`, `01:23.45`, `12.5s`, `850ms`)
     * into non-negative milliseconds, returning `null` if malformed.
     */
    fun parseTtmlTimeMs(raw: String?): Long? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null

        CLOCK_REGEX.matchEntire(value)?.let { m ->
            val hours = m.groupValues[1].takeIf { it.isNotEmpty() }?.toLongOrNull() ?: 0L
            val minutes = m.groupValues[2].toLongOrNull() ?: return null
            val seconds = m.groupValues[3].toLongOrNull() ?: return null
            val frac = parseFractionMs(m.groupValues[4])
            return ((hours * 3600L + minutes * 60L + seconds) * 1000L + frac).coerceAtLeast(0L)
        }

        METRIC_REGEX.matchEntire(value)?.let { m ->
            val number = m.groupValues[1].toDoubleOrNull() ?: return null
            val unit = m.groupValues[2].lowercase()
            val millis = when (unit) {
                "h" -> number * 3_600_000.0
                "m" -> number * 60_000.0
                "s" -> number * 1_000.0
                "ms" -> number
                else -> return null
            }
            return millis.roundToLong().coerceAtLeast(0L)
        }

        // Plain numeric seconds (e.g. "14.25")
        value.toDoubleOrNull()?.let { sec ->
            return (sec * 1_000.0).roundToLong().coerceAtLeast(0L)
        }
        return null
    }

    /**
     * Parses LRC / ELRC timestamp components `(hours?, minutes, seconds, fraction?)` to ms.
     */
    fun toMillis(
        hours: Long = 0L,
        minutes: Long,
        seconds: Long,
        fractionDigits: String = "",
    ): Long {
        val fracMs = parseFractionMs(fractionDigits)
        return ((hours * 3600L + minutes * 60L + seconds) * 1000L + fracMs).coerceAtLeast(0L)
    }

    /**
     * Converts 1..4 fractional second digits into milliseconds:
     * `"5"` -> 500ms, `"25"` -> 250ms, `"125"` -> 125ms, `"1256"` -> 126ms.
     */
    fun parseFractionMs(digits: String): Long {
        if (digits.isEmpty()) return 0L
        val normalized = when (digits.length) {
            1 -> "${digits}00"
            2 -> "${digits}0"
            3 -> digits
            else -> digits.substring(0, 3)
        }
        return normalized.toLongOrNull() ?: 0L
    }

    /**
     * Reconstructs displayable line text from timed [words] while honoring [LyricWord.isTrailingSpace].
     */
    fun joinWordsText(words: List<LyricWord>): String {
        if (words.isEmpty()) return ""
        val sb = StringBuilder(words.size * 6)
        for (i in words.indices) {
            val word = words[i]
            sb.append(word.text)
            if (word.isTrailingSpace && !word.text.endsWith(" ") && i < words.lastIndex) {
                sb.append(' ')
            }
        }
        return sb.toString().trim()
    }

    /**
     * Ensures chronological ordering and clamps inverted end timestamps safely.
     */
    fun sanitizeLine(line: LyricLine): LyricLine {
        val safeEnd = line.endTimeMs?.coerceAtLeast(line.startTimeMs)
        return if (safeEnd == line.endTimeMs) line else line.copy(endTimeMs = safeEnd)
    }
}
