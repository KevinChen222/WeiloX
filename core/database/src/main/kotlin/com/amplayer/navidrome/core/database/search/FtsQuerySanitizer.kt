package com.amplayer.navidrome.core.database.search

import java.util.Locale

/**
 * Sanitizes free-form user search queries for safe SQLite FTS4 `MATCH` execution and
 * SQL `LIKE` fallback matching (including CJK / Japanese substring queries).
 */
object FtsQuerySanitizer {

    private const val MAX_TOKENS = 12
    private const val LIKE_ESCAPE_CHAR = '\\'

    /**
     * Converts raw user input into a crash-proof SQLite FTS4 prefix query (`token1* token2*`),
     * or returns `null` if no searchable alphanumeric/CJK tokens remain.
     *
     * All FTS4 syntax metacharacters (`"`, `'`, `*`, `^`, `:`, `-`, `+`, `(`, `)`, etc.) are
     * stripped by splitting on non-letter/non-digit boundaries, and tokens are lowercased so
     * uppercase FTS4 boolean operators (`AND`, `OR`, `NOT`, `NEAR`) are treated as literals.
     */
    fun toFtsMatchQuery(rawQuery: String): String? {
        val tokens = extractTokens(rawQuery)
        if (tokens.isEmpty()) return null
        return tokens.joinToString(separator = " ") { token ->
            "${token.lowercase(Locale.ROOT)}*"
        }
    }

    /**
     * Builds an escaped SQL `LIKE` pattern (`%escaped%`) using `\` as the escape character,
     * safe against `%`, `_`, and `\` metacharacters in user input.
     */
    fun toLikePattern(rawQuery: String): String? {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return null
        val escaped = buildString(trimmed.length + 4) {
            append('%')
            for (ch in trimmed) {
                when (ch) {
                    LIKE_ESCAPE_CHAR, '%', '_' -> {
                        append(LIKE_ESCAPE_CHAR)
                        append(ch)
                    }
                    else -> append(ch)
                }
            }
            append('%')
        }
        return escaped
    }

    /**
     * Returns true when [rawQuery] contains CJK Unified Ideographs, Hiragana, Katakana,
     * or Hangul characters where SQLite's word-based FTS4 tokenizer may miss middle substrings
     * and benefit from `LIKE` augmentation.
     */
    fun containsCjk(rawQuery: String): Boolean {
        for (ch in rawQuery) {
            val block = Character.UnicodeBlock.of(ch)
            if (
                block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
                block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
                block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS ||
                block == Character.UnicodeBlock.HIRAGANA ||
                block == Character.UnicodeBlock.KATAKANA ||
                block == Character.UnicodeBlock.HANGUL_SYLLABLES ||
                block == Character.UnicodeBlock.HANGUL_JAMO
            ) {
                return true
            }
        }
        return false
    }

    internal fun extractTokens(rawQuery: String): List<String> {
        if (rawQuery.isBlank()) return emptyList()
        val result = ArrayList<String>(4)
        val current = StringBuilder()
        for (ch in rawQuery) {
            if (Character.isLetterOrDigit(ch)) {
                current.append(ch)
            } else if (current.isNotEmpty()) {
                result.add(current.toString())
                current.setLength(0)
                if (result.size >= MAX_TOKENS) break
            }
        }
        if (current.isNotEmpty() && result.size < MAX_TOKENS) {
            result.add(current.toString())
        }
        return result
    }
}
