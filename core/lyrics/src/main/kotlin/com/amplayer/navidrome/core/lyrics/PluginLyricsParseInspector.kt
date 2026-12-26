package com.amplayer.navidrome.core.lyrics

import com.amplayer.navidrome.core.lyrics.parser.ElrcLyricsParser
import com.amplayer.navidrome.core.lyrics.parser.LyricsFormat
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.lyrics.parser.PlainLyricsParser
import com.amplayer.navidrome.core.lyrics.parser.SrtLyricsParser
import com.amplayer.navidrome.core.lyrics.parser.TtmlLyricsParser
import com.amplayer.navidrome.core.lyrics.provider.PluginLyricsProvider
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginRawLyrics

/**
 * Summary of the raw [PluginRawLyrics] fields returned by a plugin before host parsing.
 */
data class PluginLyricsRawSummary(
    val hasStructuredLines: Boolean,
    val structuredLineCount: Int,
    val hasRawYrc: Boolean,
    val hasRawLrc: Boolean,
    val hasTranslation: Boolean,
    val isEmpty: Boolean,
    val hasRomanization: Boolean = false,
    val structuredTrackCount: Int = 0,
)

/**
 * Side-by-side diagnostic comparison between a plugin's [PluginRawLyrics] payload and the
 * real host-parsed [LyricsTrack] produced by [PluginLyricsProvider].
 */
data class PluginLyricsParseComparison(
    val ok: Boolean,
    val rawSummary: PluginLyricsRawSummary,
    val parsedTrack: LyricsTrack?,
    val parserFormat: String,
    val totalLineCount: Int,
    val contentLineCount: Int,
    val interludeLineCount: Int,
    val isSynced: Boolean,
    val isWordByWord: Boolean,
    val wordTimedLineCount: Int,
    val translatedLineCount: Int,
    val romanizedLineCount: Int,
    val hasTranslation: Boolean,
    val hasRomanization: Boolean,
    val timestampAnomalies: List<String>,
    val isEmptyResult: Boolean,
    val errorMessage: String? = null,
)

/**
 * Narrow public inspection helper exposing the real `:core:lyrics` parsing pipeline so runtime
 * and integration tests can verify plugin lyrics output against the host's [LyricsTrack] parser.
 */
object PluginLyricsParseInspector {

    private const val MAX_PLAUSIBLE_TIMESTAMP_MS: Long = 24L * 60L * 60L * 1_000L
    private const val WORD_START_TOLERANCE_MS: Long = 1_000L
    private val YRC_HINT_REGEX = Regex("""^\[\d+,\d+]\(\d+,\d+""")

    private val defaultParsers = LyricsParserRegistry.defaultParsers()
    private val defaultRegistry = LyricsParserRegistry(defaultParsers)
    private val defaultProvider = PluginLyricsProvider(
        pluginLyricsResolver = null,
        parserRegistry = defaultRegistry,
    )

    fun parseRawLyrics(
        song: Song,
        raw: PluginRawLyrics,
        parserRegistry: LyricsParserRegistry = defaultRegistry,
    ): PluginLyricsParseComparison {
        val hasTracks = raw.structuredTracks.any { it.lines.isNotEmpty() }
        val rawSummary = PluginLyricsRawSummary(
            hasStructuredLines = raw.lines.isNotEmpty() || hasTracks,
            structuredLineCount = if (hasTracks) raw.structuredTracks.sumOf { it.lines.size } else raw.lines.size,
            hasRawYrc = !raw.rawYrc.isNullOrBlank(),
            hasRawLrc = !raw.rawLrc.isNullOrBlank(),
            hasTranslation = !raw.translation.isNullOrBlank() ||
                raw.lines.any { !it.translation.isNullOrBlank() } ||
                raw.structuredTracks.any {
                    it.kind.equals("translation", ignoreCase = true) ||
                        it.lines.any { l -> !l.translation.isNullOrBlank() }
                },
            isEmpty = raw.isEmpty,
            hasRomanization = !raw.romanization.isNullOrBlank() ||
                raw.lines.any { !it.romanization.isNullOrBlank() || it.words.any { w -> !w.romanization.isNullOrBlank() } } ||
                raw.structuredTracks.any {
                    it.kind.equals("romanization", ignoreCase = true) ||
                        it.kind.equals("pronunciation", ignoreCase = true) ||
                        it.lines.any { l -> !l.romanization.isNullOrBlank() || l.words.any { w -> !w.romanization.isNullOrBlank() } }
                },
            structuredTrackCount = raw.structuredTracks.size,
        )
        if (raw.isEmpty) {
            return PluginLyricsParseComparison(
                ok = false,
                rawSummary = rawSummary,
                parsedTrack = null,
                parserFormat = FORMAT_EMPTY,
                totalLineCount = 0,
                contentLineCount = 0,
                interludeLineCount = 0,
                isSynced = false,
                isWordByWord = false,
                wordTimedLineCount = 0,
                translatedLineCount = 0,
                romanizedLineCount = 0,
                hasTranslation = false,
                hasRomanization = false,
                timestampAnomalies = emptyList(),
                isEmptyResult = true,
                errorMessage = "Plugin returned an empty lyrics payload",
            )
        }

        val provider = if (parserRegistry === defaultRegistry) {
            defaultProvider
        } else {
            PluginLyricsProvider(pluginLyricsResolver = null, parserRegistry = parserRegistry)
        }
        val track = provider.parsePluginLyrics(song, raw)
        if (track == null || track.isEmpty) {
            return PluginLyricsParseComparison(
                ok = false,
                rawSummary = rawSummary,
                parsedTrack = null,
                parserFormat = FORMAT_UNPARSED,
                totalLineCount = 0,
                contentLineCount = 0,
                interludeLineCount = 0,
                isSynced = false,
                isWordByWord = false,
                wordTimedLineCount = 0,
                translatedLineCount = 0,
                romanizedLineCount = 0,
                hasTranslation = false,
                hasRomanization = false,
                timestampAnomalies = emptyList(),
                isEmptyResult = true,
                errorMessage = "Host lyrics parser produced 0 lines from non-empty plugin lyrics payload",
            )
        }

        val contentLines = track.lines.filterNot { it.isInterlude }
        val interludeCount = track.lines.size - contentLines.size
        val wordTimedCount = contentLines.count { it.isWordSynced }
        val translatedCount = contentLines.count { !it.translation.isNullOrBlank() }
        val romanizedCount = contentLines.count { !it.romanization.isNullOrBlank() || it.hasWordRomanization }
        val anomalies = collectTimestampAnomalies(track)
        val format = classifyParserFormat(raw, track)
        val isEmptyContent = contentLines.isEmpty()
        val ok = !isEmptyContent && anomalies.isEmpty()

        return PluginLyricsParseComparison(
            ok = ok,
            rawSummary = rawSummary,
            parsedTrack = track,
            parserFormat = format,
            totalLineCount = track.lines.size,
            contentLineCount = contentLines.size,
            interludeLineCount = interludeCount,
            isSynced = track.isSynced,
            isWordByWord = track.isWordByWord,
            wordTimedLineCount = wordTimedCount,
            translatedLineCount = translatedCount,
            romanizedLineCount = romanizedCount,
            hasTranslation = track.hasTranslation,
            hasRomanization = track.hasRomanization,
            timestampAnomalies = anomalies,
            isEmptyResult = isEmptyContent,
            errorMessage = when {
                isEmptyContent -> "Host lyrics parser produced only interlude markers and 0 lyric lines"
                anomalies.isNotEmpty() -> "Detected ${anomalies.size} timestamp anomaly(ies): ${anomalies.first()}"
                else -> null
            },
        )
    }

    /**
     * Parses a raw lyric text probe when structured fields are unavailable, auto-routing YRC vs
     * LRC/ELRC/TTML/SRT/plain through [parseRawLyrics].
     */
    fun parseRawText(
        song: Song,
        rawText: String?,
        preferYrc: Boolean = false,
        translationText: String? = null,
    ): PluginLyricsParseComparison {
        val cleaned = rawText?.trim().orEmpty()
        if (cleaned.isEmpty()) {
            return parseRawLyrics(song, PluginRawLyrics())
        }
        val looksLikeYrc = preferYrc || cleaned.lineSequence().any { YRC_HINT_REGEX.containsMatchIn(it.trim()) }
        val raw = if (looksLikeYrc) {
            PluginRawLyrics(rawYrc = cleaned, translation = translationText)
        } else {
            PluginRawLyrics(rawLrc = cleaned, translation = translationText)
        }
        return parseRawLyrics(song, raw)
    }

    private fun collectTimestampAnomalies(track: LyricsTrack): List<String> {
        if (!track.isSynced) return emptyList()
        val anomalies = ArrayList<String>()
        var previousLineStart = -1L
        track.lines.forEachIndexed { idx, line ->
            if (line.startTimeMs > MAX_PLAUSIBLE_TIMESTAMP_MS) {
                anomalies += "line[$idx] startTimeMs=${line.startTimeMs} exceeds plausible limit"
            }
            if (previousLineStart >= 0L && line.startTimeMs < previousLineStart) {
                anomalies += "line[$idx] startTimeMs=${line.startTimeMs} regressed before previous=$previousLineStart"
            }
            val endMs = line.endTimeMs
            if (endMs != null && endMs < line.startTimeMs) {
                anomalies += "line[$idx] endTimeMs=$endMs < startTimeMs=${line.startTimeMs}"
            }
            var previousWordStart = -1L
            line.words.forEachIndexed { wordIdx, word ->
                if (word.startTimeMs + WORD_START_TOLERANCE_MS < line.startTimeMs) {
                    anomalies += "line[$idx].word[$wordIdx] startTimeMs=${word.startTimeMs} precedes line start=${line.startTimeMs}"
                }
                if (previousWordStart >= 0L && word.startTimeMs < previousWordStart) {
                    anomalies += "line[$idx].word[$wordIdx] startTimeMs=${word.startTimeMs} regressed before previous=$previousWordStart"
                }
                if (word.endTimeMs < word.startTimeMs) {
                    anomalies += "line[$idx].word[$wordIdx] endTimeMs=${word.endTimeMs} < startTimeMs=${word.startTimeMs}"
                }
                previousWordStart = word.startTimeMs
            }
            previousLineStart = line.startTimeMs
        }
        return anomalies
    }

    private fun classifyParserFormat(raw: PluginRawLyrics, track: LyricsTrack): String {
        if (raw.structuredTracks.any { it.lines.isNotEmpty() }) {
            return if (track.isWordByWord) FORMAT_STRUCTURED_WORD else FORMAT_STRUCTURED_LINE
        }
        val hasStructuredWords = raw.lines.any { it.words.isNotEmpty() }
        if (raw.lines.isNotEmpty() && hasStructuredWords && track.isWordByWord) {
            return FORMAT_STRUCTURED_WORD
        }
        if (!raw.rawYrc.isNullOrBlank() && track.isWordByWord) {
            return FORMAT_YRC
        }
        if (raw.lines.isNotEmpty()) {
            return if (track.isWordByWord) FORMAT_STRUCTURED_WORD else FORMAT_STRUCTURED_LINE
        }
        val rawLrc = raw.rawLrc?.trimStart('\uFEFF')?.trim().orEmpty()
        if (rawLrc.isNotEmpty()) {
            if (TtmlLyricsParser().canParse(rawLrc)) return LyricsFormat.TTML.name.lowercase()
            if (ElrcLyricsParser().canParse(rawLrc)) {
                return if (track.isWordByWord) LyricsFormat.ELRC.name.lowercase() else LyricsFormat.LRC.name.lowercase()
            }
            if (SrtLyricsParser().canParse(rawLrc)) return LyricsFormat.SRT.name.lowercase()
            if (PlainLyricsParser().canParse(rawLrc)) return LyricsFormat.PLAIN.name.lowercase()
        }
        return if (track.isSynced) FORMAT_LRC else FORMAT_PLAIN
    }

    const val FORMAT_EMPTY: String = "empty"
    const val FORMAT_UNPARSED: String = "unparsed"
    const val FORMAT_STRUCTURED_WORD: String = "structured_word"
    const val FORMAT_STRUCTURED_LINE: String = "structured_line"
    const val FORMAT_YRC: String = "yrc"
    const val FORMAT_LRC: String = "lrc"
    const val FORMAT_PLAIN: String = "plain"
}
