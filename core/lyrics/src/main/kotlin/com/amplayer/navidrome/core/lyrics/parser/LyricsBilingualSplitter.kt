package com.amplayer.navidrome.core.lyrics.parser

import com.amplayer.navidrome.core.model.LyricLine

/**
 * Splits inline single-line bilingual lyrics (such as `Original\u2009Translation` exported by
 * MusicTag / Apple Music / QQMusic / Netease taggers, or consistent cross-script `Original / Translation`
 * tracks) into structured [LyricLine.text] + [LyricLine.translation] fields while avoiding false
 * positives on ordinary punctuation or track credits.
 */
internal object LyricsBilingualSplitter {

    private val EXPLICIT_THIN_DELIMITERS = charArrayOf(
        '\u2009', // Thin Space (commonly used as bilingual separator in embedded LRC/FLAC tags)
        '\u2008', // Punctuation Space
        '\u200A', // Hair Space
        '\u2002', // En Space
        '\u2003', // Em Space
        '\u202F', // Narrow No-Break Space (punctuation-only right halves are rejected by hasMeaningfulContent)
        '\t',
    )

    private val SLASH_DELIMITERS = listOf(" / ", " | ", "\u3000")

    fun splitTrackLines(lines: List<LyricLine>): List<LyricLine> {
        if (lines.isEmpty()) return lines

        val eligibleCount = lines.count { isEligible(it) }
        if (eligibleCount == 0) return lines

        // Pass 0: Embedded newline inside a single timed cue (common in OpenSubsonic structuredLyrics
        // and multi-line ID3v2 SYLT where servers pack `Original\nTranslation` into one `line.value`).
        val newlineCandidates = lines.map { line ->
            if (isEligible(line) && (line.text.indexOf('\n') >= 0 || line.text.indexOf('\r') >= 0)) {
                splitByNewline(line.text)
            } else {
                null
            }
        }
        val newlineMatchCount = newlineCandidates.count { it != null }
        val allowSameScriptNewline = newlineMatchCount >= 2 && newlineMatchCount * 5 >= eligibleCount * 2

        val afterNewline = lines.mapIndexed { idx, line ->
            val split = newlineCandidates[idx]
            if (split != null && (split.distinctScripts || allowSameScriptNewline)) {
                line.copy(
                    text = split.primary,
                    translation = split.secondary,
                    romanization = line.romanization ?: split.tertiary,
                )
            } else {
                line
            }
        }

        // Pass 1: Explicit thin-space / tab bilingual separator (e.g. `Baby, baby, baby 宝贝，宝贝，宝贝`).
        val eligibleAfterNewline = afterNewline.count { isEligible(it) }
        if (eligibleAfterNewline == 0) return afterNewline

        val thinCandidates = afterNewline.map { line ->
            if (isEligible(line)) splitByExplicitDelimiter(line.text) else null
        }
        val thinMatchCount = thinCandidates.count { it != null }
        val allowSameScriptThin = thinMatchCount >= 2 && thinMatchCount * 5 >= eligibleAfterNewline * 2

        val afterThin = afterNewline.mapIndexed { idx, line ->
            val split = thinCandidates[idx]
            if (split != null && (split.distinctScripts || allowSameScriptThin)) {
                line.copy(
                    text = split.primary,
                    translation = split.secondary,
                    romanization = line.romanization ?: split.tertiary,
                )
            } else {
                line
            }
        }

        // Pass 2: Cross-script `" / "` or `" | "` separator only when consistent across the track
        // (>= 3 lines and >= 60% of eligible lines) to prevent splitting titles/credits like
        // `"Purple Rain / Prince & The Revolution"`.
        val remainingEligible = afterThin.count { isEligible(it) }
        if (remainingEligible < 3) return afterThin

        for (delimiter in SLASH_DELIMITERS) {
            val slashCandidates = afterThin.map { line ->
                if (isEligible(line)) splitBySlashDelimiter(line.text, delimiter) else null
            }
            val crossScriptCount = slashCandidates.count { it != null && it.distinctScripts }
            if (crossScriptCount >= 3 && crossScriptCount * 5 >= remainingEligible * 3) {
                return afterThin.mapIndexed { idx, line ->
                    val split = slashCandidates[idx]
                    if (split != null && split.distinctScripts) {
                        line.copy(text = split.primary, translation = split.secondary)
                    } else {
                        line
                    }
                }
            }
        }

        return afterThin
    }

    private fun isEligible(line: LyricLine): Boolean =
        !line.isInterlude &&
            !line.isWordSynced &&
            line.translation.isNullOrBlank() &&
            line.text.isNotBlank()

    private data class InlineSplit(
        val primary: String,
        val secondary: String,
        val tertiary: String? = null,
        val distinctScripts: Boolean,
    )

    private fun splitByNewline(text: String): InlineSplit? {
        val parts = text
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (parts.size < 2) return null

        val first = parts[0]
        val second = if (parts.size == 2) {
            parts[1]
        } else if (parts.size == 3 && hasMeaningfulContent(parts[2])) {
            parts[1]
        } else {
            parts.drop(1).joinToString(" ").trim()
        }
        val third = if (parts.size == 3 && hasMeaningfulContent(parts[2])) parts[2] else null
        if (!hasMeaningfulContent(first) || !hasMeaningfulContent(second)) return null

        return InlineSplit(
            primary = first,
            secondary = second,
            tertiary = third,
            distinctScripts = hasDistinctScriptFamilies(first, second),
        )
    }

    private fun splitByExplicitDelimiter(text: String): InlineSplit? {
        for (delimiter in EXPLICIT_THIN_DELIMITERS) {
            if (text.indexOf(delimiter) < 0) continue
            val rawParts = text.split(delimiter)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (rawParts.size < 2) continue

            val first = rawParts[0]
            val second = if (rawParts.size == 2) {
                rawParts[1]
            } else if (rawParts.size == 3 && hasMeaningfulContent(rawParts[2])) {
                rawParts[1]
            } else {
                rawParts.drop(1).joinToString(" ").trim()
            }
            val third = if (rawParts.size == 3 && hasMeaningfulContent(rawParts[2])) rawParts[2] else null

            if (!hasMeaningfulContent(first) || !hasMeaningfulContent(second)) continue

            return InlineSplit(
                primary = first,
                secondary = second,
                tertiary = third,
                distinctScripts = hasDistinctScriptFamilies(first, second),
            )
        }
        return null
    }

    private fun splitBySlashDelimiter(text: String, delimiter: String): InlineSplit? {
        val idx = text.indexOf(delimiter)
        if (idx <= 0) return null
        // Only split cleanly when the delimiter appears once (avoid splitting multi-slash credits).
        if (text.indexOf(delimiter, idx + delimiter.length) >= 0) return null

        val left = text.substring(0, idx).trim()
        val right = text.substring(idx + delimiter.length).trim()
        if (!hasMeaningfulContent(left) || !hasMeaningfulContent(right)) return null

        return InlineSplit(
            primary = left,
            secondary = right,
            distinctScripts = hasDistinctScriptFamilies(left, right),
        )
    }

    private fun hasMeaningfulContent(s: String): Boolean =
        s.any { Character.isLetterOrDigit(it) }

    private fun hasDistinctScriptFamilies(left: String, right: String): Boolean {
        val leftCounts = countScripts(left)
        val rightCounts = countScripts(right)
        val leftScript = leftCounts.dominant()
        val rightScript = rightCounts.dominant()
        if (leftScript == ScriptFamily.OTHER || rightScript == ScriptFamily.OTHER) return false
        if (leftScript != rightScript) return true
        // When one half is pure Latin and the other mixes in CJK/Kana/Hangul/Cyrillic/Arabic
        // (e.g. an English lyric translated into Chinese while retaining an untranslated name
        // like `"DJ play it DJ放歌"` or `"Opus line Opus翻译"`), they are still cross-script.
        val leftHasNonLatin = leftCounts.nonLatinTotal > 0
        val rightHasNonLatin = rightCounts.nonLatinTotal > 0
        if (leftHasNonLatin != rightHasNonLatin) return true
        return false
    }

    private enum class ScriptFamily {
        LATIN,
        CJK_HAN,
        JAPANESE,
        KOREAN,
        CYRILLIC,
        ARABIC,
        OTHER,
    }

    private data class ScriptCounts(
        val latin: Int,
        val han: Int,
        val kana: Int,
        val hangul: Int,
        val cyrillic: Int,
        val arabic: Int,
    ) {
        val nonLatinTotal: Int get() = han + kana + hangul + cyrillic + arabic

        fun dominant(): ScriptFamily {
            // Japanese mixes Kana + Kanji (Han); classify as JAPANESE when Kana is present.
            if (kana > 0 && kana + han >= latin && kana + han >= hangul) return ScriptFamily.JAPANESE
            val max = maxOf(latin, han, hangul, cyrillic, arabic)
            if (max == 0) return ScriptFamily.OTHER
            return when (max) {
                han -> ScriptFamily.CJK_HAN
                latin -> ScriptFamily.LATIN
                hangul -> ScriptFamily.KOREAN
                cyrillic -> ScriptFamily.CYRILLIC
                arabic -> ScriptFamily.ARABIC
                else -> ScriptFamily.OTHER
            }
        }
    }

    private fun countScripts(text: String): ScriptCounts {
        var latin = 0
        var han = 0
        var kana = 0
        var hangul = 0
        var cyrillic = 0
        var arabic = 0

        for (ch in text) {
            val block = Character.UnicodeBlock.of(ch) ?: continue
            when {
                ch in 'A'..'Z' || ch in 'a'..'z' ||
                    block == Character.UnicodeBlock.LATIN_1_SUPPLEMENT ||
                    block == Character.UnicodeBlock.LATIN_EXTENDED_A ||
                    block == Character.UnicodeBlock.LATIN_EXTENDED_B -> latin++

                block == Character.UnicodeBlock.HIRAGANA ||
                    block == Character.UnicodeBlock.KATAKANA ||
                    block == Character.UnicodeBlock.KATAKANA_PHONETIC_EXTENSIONS -> kana++

                block == Character.UnicodeBlock.HANGUL_SYLLABLES ||
                    block == Character.UnicodeBlock.HANGUL_JAMO ||
                    block == Character.UnicodeBlock.HANGUL_COMPATIBILITY_JAMO -> hangul++

                block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
                    block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
                    block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS -> han++

                block == Character.UnicodeBlock.CYRILLIC -> cyrillic++
                block == Character.UnicodeBlock.ARABIC -> arabic++
            }
        }

        return ScriptCounts(
            latin = latin,
            han = han,
            kana = kana,
            hangul = hangul,
            cyrillic = cyrillic,
            arabic = arabic,
        )
    }
}
