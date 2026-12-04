package com.amplayer.navidrome.core.lyrics.parser

import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import java.util.Locale

/**
 * Recognized lyric payload format handled by a [LyricsParser] strategy.
 */
enum class LyricsFormat {
    TTML,
    ELRC,
    LRC,
    SRT,
    PLAIN,
}

/**
 * Contextual metadata supplied to a [LyricsParser] when parsing raw lyric text.
 */
data class LyricsParseContext(
    val songId: String,
    val serverId: ServerId,
    val source: LyricsSource,
    val language: String? = null,
    val displayTitle: String? = null,
    val displayArtist: String? = null,
    val baseOffsetMs: Long = 0L,
    val injectInterludes: Boolean = true,
    val preferredTranslationLanguage: String = Locale.getDefault().toLanguageTag().ifBlank { "zh-Hans" },
)

/**
 * Strategy interface for pluggable lyric format parsers (Open-Closed Principle).
 *
 * Lower [priority] values are evaluated first by [LyricsParserRegistry].
 */
interface LyricsParser {
    val format: LyricsFormat
    val priority: Int

    fun canParse(rawText: String): Boolean

    fun parse(
        rawText: String,
        context: LyricsParseContext,
    ): LyricsTrack?
}

/**
 * Priority-ordered registry of [LyricsParser] implementations.
 *
 * Adding a new lyric format only requires registering a new [LyricsParser] implementation
 * without modifying existing parsers or repository logic.
 */
class LyricsParserRegistry(
    parsers: Collection<LyricsParser> = defaultParsers(),
) {
    private val orderedParsers: List<LyricsParser> = parsers.sortedBy { it.priority }

    fun parse(
        rawText: String,
        context: LyricsParseContext,
    ): LyricsTrack? {
        val trimmed = rawText.trimStart('\uFEFF').trim()
        if (trimmed.isEmpty()) return null

        for (parser in orderedParsers) {
            if (!parser.canParse(trimmed)) continue
            val parsed = runCatching { parser.parse(trimmed, context) }.getOrNull()
            if (parsed != null && !parsed.isEmpty) {
                return if (context.injectInterludes && parsed.isSynced) {
                    parsed.copy(lines = LyricsInterludeInjector.inject(parsed.lines))
                } else {
                    parsed
                }
            }
        }
        return null
    }

    companion object {
        fun defaultParsers(): List<LyricsParser> = listOf(
            TtmlLyricsParser(),
            ElrcLyricsParser(),
            SrtLyricsParser(),
            PlainLyricsParser(),
        )
    }
}
