package com.amplayer.navidrome.core.lyrics.parser

import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricWord
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.VoiceAgent
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * Apple Music TTML 1.0/2.0 parser (`<tt>`, `<p>`, syllable `<span>`, `ttm:agent="v1"/"v2"`,
 * `ttm:role="x-bg"` background vocals, and `x-translation` / `x-roman` bilingual tracks).
 */
class TtmlLyricsParser : LyricsParser {

    override val format: LyricsFormat = LyricsFormat.TTML
    override val priority: Int = 10

    override fun canParse(rawText: String): Boolean {
        var start = 0
        val length = rawText.length
        while (start < length && rawText[start].isWhitespace()) {
            start += 1
        }
        if (start >= length) return false
        val first = rawText[start]
        val startsWithXmlTag = first == '<' ||
            (first == '\uFEFF' && start + 1 < length && rawText[start + 1] == '<')
        if (!startsWithXmlTag) return false
        val end = minOf(length, start + 4096)
        return rawText.substring(start, end).contains("<tt", ignoreCase = true)
    }

    override fun parse(rawText: String, context: LyricsParseContext): LyricsTrack? {
        val document = TtmlXmlUtil.parseXmlDocument(rawText.trimStart('\uFEFF').trim()) ?: return null
        val root = document.documentElement ?: return null
        if (!root.localOrTagName().equals("tt", ignoreCase = true)) return null

        val rootLang = root.attrByLocalName("lang") ?: context.language
        val preferredTag = parseBcp47Tag(context.preferredTranslationLanguage)
        val agentMap = extractAgents(root)
        val metadataTranslations = extractMetadataTextMap(root, "translation", preferredTag)
        val metadataRomans = extractMetadataTextMap(root, "transliteration", preferredTag)

        val body = root.directChildElements().firstOrNull {
            it.localOrTagName().equals("body", ignoreCase = true)
        } ?: return null

        val paragraphs = body.findElementsByLocalName("p")
        if (paragraphs.isEmpty()) return null

        val parsedLines = paragraphs.mapNotNull { p ->
            parseParagraph(p, agentMap, metadataTranslations, metadataRomans, preferredTag)
        }
        if (parsedLines.isEmpty()) return null

        val sorted = LyricsRubyParser.extractTrackFurigana(
            LyricsBilingualSplitter.splitTrackLines(
                parsedLines.sortedBy { it.startTimeMs },
            ),
        ).toImmutableList()
        val isSynced = sorted.any { it.startTimeMs > 0L || it.endTimeMs != null || it.isWordSynced }

        return LyricsTrack(
            songId = context.songId,
            serverId = context.serverId,
            lines = sorted,
            source = context.source,
            language = rootLang,
            displayTitle = context.displayTitle,
            displayArtist = context.displayArtist,
            offsetMs = context.baseOffsetMs,
            isSynced = isSynced,
        )
    }

    private fun parseParagraph(
        p: Element,
        agentMap: Map<String, VoiceAgent>,
        metadataTranslations: Map<String, ScoredText>,
        metadataRomans: Map<String, ScoredText>,
        preferredTag: Bcp47Tag,
    ): LyricLine? {
        val pBegin = LyricsTimestampUtil.parseTtmlTimeMs(p.attrByLocalName("begin"))
        val pEnd = LyricsTimestampUtil.parseTtmlTimeMs(p.attrByLocalName("end"))
        val voiceAgent = resolveAgent(p.attrByLocalName("agent"), agentMap)
        val key = p.attrByLocalName("key")

        val words = ArrayList<LyricWord>()
        val bgLines = ArrayList<LyricLine>()
        val metaTrans = key?.let { metadataTranslations[it] }
        val metaRoman = key?.let { metadataRomans[it] }
        var translation: String? = metaTrans?.text
        var bestTranslationScore: Int = metaTrans?.score ?: Int.MIN_VALUE
        var romanization: String? = metaRoman?.text
        var romanTimedSpans: List<TimedPronunciationSpan> = metaRoman?.timedSpans.orEmpty()
        var bestRomanScore: Int = metaRoman?.score ?: Int.MIN_VALUE
        val plainText = StringBuilder()

        val children = p.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            when (node.nodeType) {
                Node.TEXT_NODE -> appendTextNode(node.textContent.orEmpty(), plainText, words)
                Node.ELEMENT_NODE -> {
                    val el = node as Element
                    val tag = el.localOrTagName().lowercase()
                    if (tag == "br") {
                        plainText.append(' ')
                        continue
                    }
                    if (tag != "span") continue
                    when (el.attrByLocalName("role")?.lowercase().orEmpty()) {
                        "x-bg" -> parseBackgroundSpan(el, pBegin, pEnd, preferredTag)?.let(bgLines::add)
                        "x-translation" -> el.textContent?.trim()?.takeIf { it.isNotEmpty() }?.let { candidateText ->
                            val score = scoreBcp47Language(el.attrByLocalName("lang"), preferredTag)
                            if (translation == null || score > bestTranslationScore) {
                                translation = candidateText
                                bestTranslationScore = score
                            }
                        }
                        "x-roman" -> {
                            val timed = LyricsWordPronunciationAligner.extractTtmlTimedSpans(el, pEnd)
                            val candidateText = if (timed.isNotEmpty()) {
                                LyricsWordPronunciationAligner.joinSpansText(timed)
                            } else {
                                el.textContent?.trim().orEmpty()
                            }
                            if (candidateText.isNotEmpty()) {
                                val score = scoreBcp47Language(el.attrByLocalName("lang"), preferredTag)
                                if (romanization == null || score > bestRomanScore ||
                                    (score == bestRomanScore && timed.isNotEmpty() && romanTimedSpans.isEmpty())
                                ) {
                                    romanization = candidateText
                                    romanTimedSpans = timed
                                    bestRomanScore = score
                                }
                            }
                        }
                        else -> extractSyllableSpan(el, pBegin, pEnd, words, plainText)
                    }
                }
            }
        }

        val normalizedWords = normalizeTrailingSpaces(words)
        val resolvedWords = if (normalizedWords.isNotEmpty() && romanTimedSpans.isNotEmpty()) {
            LyricsWordPronunciationAligner.alignToWords(normalizedWords, romanTimedSpans) ?: normalizedWords
        } else {
            normalizedWords
        }
        val mainText = if (resolvedWords.isNotEmpty()) {
            LyricsTimestampUtil.joinWordsText(resolvedWords)
        } else {
            plainText.toString().replace(WHITESPACE_REGEX, " ").trim()
        }
        if (mainText.isEmpty() && bgLines.isEmpty()) return null

        val startMs = pBegin ?: resolvedWords.firstOrNull()?.startTimeMs ?: bgLines.firstOrNull()?.startTimeMs ?: 0L
        val endMs = (pEnd ?: resolvedWords.lastOrNull()?.endTimeMs)?.coerceAtLeast(startMs)
        return LyricLine(
            startTimeMs = startMs,
            endTimeMs = endMs,
            text = mainText,
            words = resolvedWords.toImmutableList(),
            translation = translation,
            romanization = romanization,
            voiceAgent = voiceAgent,
            backgroundLines = bgLines.toImmutableList(),
        )
    }

    private fun parseBackgroundSpan(
        bgSpan: Element,
        parentBegin: Long?,
        parentEnd: Long?,
        preferredTag: Bcp47Tag,
    ): LyricLine? {
        val bgBegin = LyricsTimestampUtil.parseTtmlTimeMs(bgSpan.attrByLocalName("begin")) ?: parentBegin
        val bgEnd = LyricsTimestampUtil.parseTtmlTimeMs(bgSpan.attrByLocalName("end")) ?: parentEnd
        val bgWords = ArrayList<LyricWord>()
        var bgTranslation: String? = null
        var bestBgTranslationScore = Int.MIN_VALUE
        var bgRoman: String? = null
        var bgRomanSpans: List<TimedPronunciationSpan> = emptyList()
        var bestBgRomanScore = Int.MIN_VALUE
        val textBuilder = StringBuilder()

        val children = bgSpan.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            when (node.nodeType) {
                Node.TEXT_NODE -> appendTextNode(node.textContent.orEmpty(), textBuilder, bgWords)
                Node.ELEMENT_NODE -> {
                    val child = node as Element
                    if (!child.localOrTagName().equals("span", ignoreCase = true)) continue
                    when (child.attrByLocalName("role")?.lowercase().orEmpty()) {
                        "x-translation" -> child.textContent?.trim()?.takeIf { it.isNotEmpty() }?.let { candidateText ->
                            val score = scoreBcp47Language(child.attrByLocalName("lang"), preferredTag)
                            if (bgTranslation == null || score > bestBgTranslationScore) {
                                bgTranslation = candidateText
                                bestBgTranslationScore = score
                            }
                        }
                        "x-roman" -> {
                            val timed = LyricsWordPronunciationAligner.extractTtmlTimedSpans(child, bgEnd)
                            val candidateText = if (timed.isNotEmpty()) {
                                LyricsWordPronunciationAligner.joinSpansText(timed)
                            } else {
                                child.textContent?.trim().orEmpty()
                            }
                            if (candidateText.isNotEmpty()) {
                                val score = scoreBcp47Language(child.attrByLocalName("lang"), preferredTag)
                                if (bgRoman == null || score > bestBgRomanScore ||
                                    (score == bestBgRomanScore && timed.isNotEmpty() && bgRomanSpans.isEmpty())
                                ) {
                                    bgRoman = candidateText
                                    bgRomanSpans = timed
                                    bestBgRomanScore = score
                                }
                            }
                        }
                        else -> extractSyllableSpan(child, bgBegin, bgEnd, bgWords, textBuilder)
                    }
                }
            }
        }

        val strippedBgWords = stripOuterParentheses(normalizeTrailingSpaces(bgWords))
        val cleanedWords = if (strippedBgWords.isNotEmpty() && bgRomanSpans.isNotEmpty()) {
            LyricsWordPronunciationAligner.alignToWords(strippedBgWords, bgRomanSpans) ?: strippedBgWords
        } else {
            strippedBgWords
        }
        val text = if (cleanedWords.isNotEmpty()) {
            LyricsTimestampUtil.joinWordsText(cleanedWords)
        } else {
            TtmlXmlUtil.stripWrappingParens(textBuilder.toString().replace(WHITESPACE_REGEX, " ").trim())
        }
        if (text.isEmpty()) return null

        val startMs = bgBegin ?: cleanedWords.firstOrNull()?.startTimeMs ?: 0L
        val endMs = (bgEnd ?: cleanedWords.lastOrNull()?.endTimeMs)?.coerceAtLeast(startMs)
        return LyricLine(
            startTimeMs = startMs,
            endTimeMs = endMs,
            text = text,
            words = cleanedWords.toImmutableList(),
            translation = bgTranslation,
            romanization = bgRoman,
            voiceAgent = VoiceAgent.BACKGROUND,
            backgroundLines = persistentListOf(),
        )
    }

    private fun appendTextNode(raw: String, plainText: StringBuilder, words: MutableList<LyricWord>) {
        if (raw.isEmpty()) return
        plainText.append(raw)
        if (raw.any { it.isWhitespace() } && words.isNotEmpty()) {
            words[words.lastIndex] = words.last().copy(isTrailingSpace = true)
        }
    }

    private fun extractSyllableSpan(
        span: Element,
        fallbackBegin: Long?,
        fallbackEnd: Long?,
        outWords: MutableList<LyricWord>,
        plainText: StringBuilder,
    ) {
        val rawText = span.textContent.orEmpty()
        val hasTrailingSpace = rawText.endsWith(" ") || rawText.endsWith("\t")
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            if (rawText.any { it.isWhitespace() } && outWords.isNotEmpty()) {
                outWords[outWords.lastIndex] = outWords.last().copy(isTrailingSpace = true)
            }
            return
        }
        plainText.append(rawText)
        val begin = LyricsTimestampUtil.parseTtmlTimeMs(span.attrByLocalName("begin")) ?: fallbackBegin ?: return
        val end = (LyricsTimestampUtil.parseTtmlTimeMs(span.attrByLocalName("end")) ?: fallbackEnd ?: begin)
            .coerceAtLeast(begin)
        outWords.add(LyricWord(text = trimmed, startTimeMs = begin, endTimeMs = end, isTrailingSpace = hasTrailingSpace))
    }

    private fun extractAgents(root: Element): Map<String, VoiceAgent> {
        val result = LinkedHashMap<String, VoiceAgent>()
        var personIndex = 0
        for (el in root.findElementsByLocalName("agent")) {
            val id = el.attrByLocalName("id") ?: continue
            val type = el.attrByLocalName("type")?.lowercase().orEmpty()
            result[id] = when {
                type == "group" -> VoiceAgent.GROUP
                id.equals("v2", ignoreCase = true) -> VoiceAgent.SECONDARY
                id.equals("v1", ignoreCase = true) -> VoiceAgent.PRIMARY
                personIndex >= 1 -> VoiceAgent.SECONDARY
                else -> VoiceAgent.PRIMARY
            }
            if (type == "person" || type.isEmpty()) personIndex++
        }
        return result
    }

    private fun resolveAgent(agentId: String?, map: Map<String, VoiceAgent>): VoiceAgent {
        if (agentId.isNullOrBlank()) return VoiceAgent.PRIMARY
        map[agentId]?.let { return it }
        return when {
            agentId.equals("v2", ignoreCase = true) -> VoiceAgent.SECONDARY
            agentId.contains("group", ignoreCase = true) -> VoiceAgent.GROUP
            else -> VoiceAgent.PRIMARY
        }
    }

    private fun extractMetadataTextMap(
        root: Element,
        containerLocalName: String,
        preferredTag: Bcp47Tag,
    ): Map<String, ScoredText> {
        val result = LinkedHashMap<String, ScoredText>()
        for (container in root.findElementsByLocalName(containerLocalName)) {
            if (containerLocalName == "translation" &&
                container.attrByLocalName("type")?.equals("replacement", ignoreCase = true) == true
            ) {
                continue
            }
            val containerLang = container.attrByLocalName("lang")
            val containerScore = scoreBcp47Language(containerLang, preferredTag)
            for (textEl in container.findElementsByLocalName("text")) {
                val key = textEl.attrByLocalName("for") ?: continue
                val timedSpans = if (containerLocalName == "transliteration") {
                    LyricsWordPronunciationAligner.extractTtmlTimedSpans(textEl)
                } else {
                    emptyList()
                }
                val value = if (timedSpans.isNotEmpty()) {
                    LyricsWordPronunciationAligner.joinSpansText(timedSpans)
                } else {
                    textEl.textContent?.trim().orEmpty()
                }.takeIf { it.isNotEmpty() } ?: continue
                val entryLang = textEl.attrByLocalName("lang") ?: containerLang
                val score = if (entryLang === containerLang) {
                    containerScore
                } else {
                    scoreBcp47Language(entryLang, preferredTag)
                }
                val existing = result[key]
                if (existing == null || score > existing.score ||
                    (score == existing.score && timedSpans.isNotEmpty() && existing.timedSpans.isEmpty())
                ) {
                    result[key] = ScoredText(text = value, score = score, timedSpans = timedSpans)
                }
            }
        }
        return result
    }

    private data class ScoredText(
        val text: String,
        val score: Int,
        val timedSpans: List<TimedPronunciationSpan> = emptyList(),
    )

    internal data class Bcp47Tag(
        val rawNormalized: String,
        val primary: String,
        val script: String?,
        val region: String?,
    )

    internal companion object {
        internal fun parseBcp47Tag(raw: String?): Bcp47Tag {
            val normalized = raw?.trim()?.replace('_', '-')?.lowercase().orEmpty()
            if (normalized.isEmpty()) return Bcp47Tag("", "", null, null)
            val tokens = normalized.split('-').filter { it.isNotEmpty() }
            val primary = tokens.firstOrNull().orEmpty()
            var explicitScript: String? = null
            var region: String? = null
            for (i in 1 until tokens.size) {
                val token = tokens[i]
                // Stop before BCP-47 singleton extensions (e.g. -u-, -x-)
                if (token.length == 1) break
                if (explicitScript == null && token.length == 4 && token.all { it in 'a'..'z' }) {
                    explicitScript = token
                } else if (region == null && ((token.length == 2 && token.all { it in 'a'..'z' }) ||
                        (token.length == 3 && token.all { it in '0'..'9' }))
                ) {
                    region = token
                }
            }
            val effectiveScript = explicitScript ?: if (primary == "zh") {
                when (region) {
                    "cn", "sg", "my" -> "hans"
                    "tw", "hk", "mo" -> "hant"
                    else -> null
                }
            } else {
                null
            }
            return Bcp47Tag(
                rawNormalized = normalized,
                primary = primary,
                script = effectiveScript,
                region = region,
            )
        }

        /**
         * Scores how closely a TTML candidate `xml:lang` matches [preferred] using BCP-47
         * primary language, inferred Chinese script (`zh-CN` -> `hans`, `zh-TW` -> `hant`), and region.
         */
        internal fun scoreBcp47Language(candidateLang: String?, preferred: Bcp47Tag): Int {
            val candidate = parseBcp47Tag(candidateLang)
            if (candidate.primary.isEmpty()) return 10
            if (preferred.primary.isEmpty()) return 20
            if (candidate.rawNormalized == preferred.rawNormalized) return 100
            if (candidate.primary != preferred.primary) return 0

            val sameRegion = candidate.region != null && candidate.region == preferred.region
            val candScript = candidate.script
            val prefScript = preferred.script
            return when {
                candScript != null && prefScript != null && candScript == prefScript && sameRegion -> 90
                candScript != null && prefScript != null && candScript == prefScript -> 80
                candScript != null && prefScript != null && candScript != prefScript -> 25
                sameRegion -> 65
                else -> 50
            }
        }

        private val WHITESPACE_REGEX = Regex("\\s+")
    }

    private fun normalizeTrailingSpaces(words: List<LyricWord>): List<LyricWord> =
        words.mapIndexed { idx, w -> if (idx == words.lastIndex && w.isTrailingSpace) w.copy(isTrailingSpace = false) else w }

    private fun stripOuterParentheses(words: List<LyricWord>): List<LyricWord> {
        if (words.isEmpty()) return words
        val first = words.first().text
        val last = words.last().text
        if (!first.startsWith("(") || !last.endsWith(")")) return words

        val copy = words.toMutableList()
        if (copy.size == 1) {
            val stripped = TtmlXmlUtil.stripWrappingParens(copy[0].text)
            return if (stripped.isEmpty()) emptyList() else listOf(copy[0].copy(text = stripped))
        }
        val newFirst = first.removePrefix("(").trimStart()
        val newLast = last.removeSuffix(")").trimEnd()
        if (newFirst.isEmpty()) copy.removeAt(0) else copy[0] = copy[0].copy(text = newFirst)
        if (copy.isNotEmpty()) {
            val lastIdx = copy.lastIndex
            if (newLast.isEmpty()) copy.removeAt(lastIdx) else copy[lastIdx] = copy[lastIdx].copy(text = newLast)
        }
        return copy
    }
}
