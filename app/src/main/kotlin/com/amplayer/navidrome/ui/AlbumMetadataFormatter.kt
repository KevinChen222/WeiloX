package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.Song
import java.util.Locale

/**
 * Pure Kotlin formatting helpers for the Album Detail header metadata row, optional album
 * description, track index labels, and footer summary.
 */
internal object AlbumMetadataFormatter {
    const val MAX_DISPLAY_GENRES: Int = 2
    const val GENRE_JOIN_SEPARATOR: String = " / "
    const val METADATA_DOT_SEPARATOR: String = " · "

    // Common multi-genre delimiters: ASCII/full-width slash, comma, semicolon, ideographic comma,
    // middle dot / bullet, vertical bar, and ID3v2.4 NUL separator. Deliberately excludes `&` and
    // `-` so genres like "R&B", "Rock & Roll", "Hip-Hop", and "K-Pop" remain intact.
    private val GENRE_DELIMITER_REGEX = Regex("""[/／,，;；、·•|\u0000]+""")
    private val MULTIPLE_SPACES_REGEX = Regex("""\s+""")
    private val MULTIPLE_NEWLINES_REGEX = Regex("""\n{3,}""")

    /**
     * Resolves at most [maxGenres] clean, deduplicated genre labels from [albumGenres] (falling
     * back to [fallbackSongGenres] when the album carries no genres). Multi-genre entries joined
     * by common delimiters are split, trimmed, and deduplicated case-insensitively while
     * preserving original casing and first-seen order.
     */
    fun resolveDisplayGenres(
        albumGenres: List<String>,
        fallbackSongGenres: List<String> = emptyList(),
        maxGenres: Int = MAX_DISPLAY_GENRES,
    ): List<String> {
        val cap = maxGenres.coerceAtLeast(0)
        if (cap == 0) return emptyList()

        val fromAlbum = extractUniqueGenres(albumGenres, cap)
        if (fromAlbum.isNotEmpty()) return fromAlbum
        return extractUniqueGenres(fallbackSongGenres, cap)
    }

    /**
     * Formats up to [maxGenres] genres joined with [separator] (e.g. `"国语流行 / 电子"`), or
     * returns `null` when no valid genre exists.
     */
    fun formatDisplayGenres(
        albumGenres: List<String>,
        fallbackSongGenres: List<String> = emptyList(),
        maxGenres: Int = MAX_DISPLAY_GENRES,
        separator: String = GENRE_JOIN_SEPARATOR,
    ): String? {
        val resolved = resolveDisplayGenres(
            albumGenres = albumGenres,
            fallbackSongGenres = fallbackSongGenres,
            maxGenres = maxGenres,
        )
        return resolved.takeIf { it.isNotEmpty() }?.joinToString(separator)
    }

    /**
     * Builds the text prefix preceding the audio quality badge in the album header metadata row:
     * `"曲风1 / 曲风2 · 2015年"`, omitting missing parts cleanly without dangling separators.
     */
    fun formatMetadataPrefix(
        albumGenres: List<String>,
        year: Int?,
        fallbackSongGenres: List<String> = emptyList(),
        maxGenres: Int = MAX_DISPLAY_GENRES,
    ): String = buildList {
        formatDisplayGenres(
            albumGenres = albumGenres,
            fallbackSongGenres = fallbackSongGenres,
            maxGenres = maxGenres,
        )?.let(::add)
        year?.takeIf { it > 0 }?.let { add("${it}年") }
    }.joinToString(METADATA_DOT_SEPARATOR)

    /**
     * Resolves the representative audio quality badge for an album's tracks, preferring Hi-Res
     * Lossless > Lossless > first known lossy format, and ignoring unknown placeholders.
     */
    fun resolveAlbumQualityBadge(songs: List<Song>): AudioQualityBadge? {
        if (songs.isEmpty()) return null
        var bestLossless: AudioQualityBadge? = null
        var firstKnownLossy: AudioQualityBadge? = null
        for (song in songs) {
            when (val badge = song.sourceQualityBadge) {
                is AudioQualityBadge.HiResLossless -> return badge
                is AudioQualityBadge.Lossless -> if (bestLossless == null) bestLossless = badge
                is AudioQualityBadge.Lossy -> {
                    val isUnknownPlaceholder =
                        badge.format == AudioFormat.UNKNOWN && (badge.bitRateKbps ?: 0) <= 0
                    if (!isUnknownPlaceholder && firstKnownLossy == null) {
                        firstKnownLossy = badge
                    }
                }
                is AudioQualityBadge.Transcoded -> {
                    if (firstKnownLossy == null) firstKnownLossy = badge
                }
            }
        }
        return bestLossless ?: firstKnownLossy
    }

    /**
     * Maps an [AudioQualityBadge] to its localized compact album metadata label.
     */
    fun resolveQualityLabel(badge: AudioQualityBadge?): String? = when (badge) {
        is AudioQualityBadge.HiResLossless -> "高解析度无损"
        is AudioQualityBadge.Lossless -> "无损"
        null -> null
        else -> badge.label
    }

    /**
     * Formats the displayed track number on an album row using positive metadata [trackNumber],
     * falling back to 1-based [fallbackZeroBasedIndex].
     */
    fun formatTrackNumber(trackNumber: Int?, fallbackZeroBasedIndex: Int): String {
        val number = trackNumber?.takeIf { it > 0 } ?: (fallbackZeroBasedIndex.coerceAtLeast(0) + 1)
        return number.toString()
    }

    /**
     * Formats the bottom album summary line (`"10 首歌曲 · 约 42 分钟"`), omitting duration when
     * track durations are unavailable.
     */
    fun formatAlbumFooterSummary(songCount: Int, totalDurationMs: Long): String {
        if (songCount <= 0) return ""
        val safeDurationMs = totalDurationMs.coerceAtLeast(0L)
        if (safeDurationMs == 0L) {
            return "$songCount 首歌曲"
        }
        val totalMinutes = (safeDurationMs / 60_000L).coerceAtLeast(1L)
        return "$songCount 首歌曲 · 约 $totalMinutes 分钟"
    }

    /**
     * Normalizes optional album editorial description text for the collapsible 2-line preview,
     * returning `null` when empty or whitespace-only.
     */
    fun normalizeAlbumDescription(rawDescription: String?): String? {
        if (rawDescription.isNullOrBlank()) return null
        val normalized = rawDescription
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()
            .replace(MULTIPLE_NEWLINES_REGEX, "\n\n")
        return normalized.takeIf { it.isNotBlank() }
    }

    private fun extractUniqueGenres(rawEntries: List<String>, cap: Int): List<String> {
        if (rawEntries.isEmpty() || cap <= 0) return emptyList()
        val seenKeys = HashSet<String>(cap * 2)
        val result = ArrayList<String>(cap)
        for (raw in rawEntries) {
            if (raw.isBlank()) continue
            val parts = GENRE_DELIMITER_REGEX.split(raw)
            for (part in parts) {
                val cleaned = part.trim().replace(MULTIPLE_SPACES_REGEX, " ")
                if (cleaned.isEmpty()) continue
                val key = cleaned.lowercase(Locale.ROOT)
                if (seenKeys.add(key)) {
                    result.add(cleaned)
                    if (result.size >= cap) return result
                }
            }
        }
        return result
    }
}
