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
        val sample = rawText.trimStart().take(4096)
        return sample.contains("<tt", ignoreCase = true) &&
            (sample.startsWith("<") || sample.startsWith("\uFEFF<"))
    }

    override fun parse(rawText: String, context: LyricsParseContext): LyricsTrack? {
        val document = TtmlXmlUtil.parseXmlDocument(rawText.trimStart('\uFEFF').trim()) ?: return null
        val root = document.documentElement ?: return null
        if (!root.localOrTagName().equals("tt", ignoreCase = true)) return null

        val rootLang = root.attrByLocalName("lang") ?: context.language
        val agentMap = extractAgents(root)
        val metadataTranslations = extractMetadataTextMap(root, "translation")
        val metadataRomans = extractMetadataTextMap(root, "transliteration")

        val body = root.directChildElements().firstOrNull {
            it.localOrTagName().equals("body", ignoreCase = true)
        } ?: return null

        val paragraphs = body.findElementsByLocalName("p")
        if (paragraphs.isEmpty()) return null

        val parsedLines = paragraphs.mapNotNull { p ->
            parseParagraph(p, agentMap, metadataTranslations, metadataRomans)
        }
        if (parsedLines.isEmpty()) return null

        val sorted = LyricsBilingualSplitter.splitTrackLines(
            parsedLines.sortedBy { it.startTimeMs },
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
        metadataTranslations: Map<String, String>,
        metadataRomans: Map<String, String>,
    ): LyricLine? {
        val pBegin = LyricsTimestampUtil.parseTtmlTimeMs(p.attrByLocalName("begin"))
        val pEnd = LyricsTimestampUtil.parseTtmlTimeMs(p.attrByLocalName("end"))
        val voiceAgent = resolveAgent(p.attrByLocalName("agent"), agentMap)
        val key = p.attrByLocalName("key")

        val words = ArrayList<LyricWord>()
        val bgLines = ArrayList<LyricLine>()
        var translation: String? = key?.let { metadataTranslations[it] }
        var romanization: String? = key?.let { metadataRomans[it] }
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
                        "x-bg" -> parseBackgroundSpan(el, pBegin, pEnd)?.let(bgLines::add)
                        "x-translation" -> el.textContent?.trim()?.takeIf { it.isNotEmpty() }?.let { translation = it }
                        "x-roman" -> el.textContent?.trim()?.takeIf { it.isNotEmpty() }?.let { romanization = it }
                        else -> extractSyllableSpan(el, pBegin, pEnd, words, plainText)
                    }
                }
            }
        }

        val resolvedWords = normalizeTrailingSpaces(words)
        val mainText = if (resolvedWords.isNotEmpty()) {
            LyricsTimestampUtil.joinWordsText(resolvedWords)
        } else {
            plainText.toString().replace(Regex("\\s+"), " ").trim()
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

    private fun parseBackgroundSpan(bgSpan: Element, parentBegin: Long?, parentEnd: Long?): LyricLine? {
        val bgBegin = LyricsTimestampUtil.parseTtmlTimeMs(bgSpan.attrByLocalName("begin")) ?: parentBegin
        val bgEnd = LyricsTimestampUtil.parseTtmlTimeMs(bgSpan.attrByLocalName("end")) ?: parentEnd
        val bgWords = ArrayList<LyricWord>()
        var bgTranslation: String? = null
        var bgRoman: String? = null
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
                        "x-translation" -> bgTranslation = child.textContent?.trim()?.takeIf { it.isNotEmpty() }
                        "x-roman" -> bgRoman = child.textContent?.trim()?.takeIf { it.isNotEmpty() }
                        else -> extractSyllableSpan(child, bgBegin, bgEnd, bgWords, textBuilder)
                    }
                }
            }
        }

        val cleanedWords = stripOuterParentheses(normalizeTrailingSpaces(bgWords))
        val text = if (cleanedWords.isNotEmpty()) {
            LyricsTimestampUtil.joinWordsText(cleanedWords)
        } else {
            TtmlXmlUtil.stripWrappingParens(textBuilder.toString().replace(Regex("\\s+"), " ").trim())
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

    private fun extractMetadataTextMap(root: Element, containerLocalName: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (container in root.findElementsByLocalName(containerLocalName)) {
            for (textEl in container.findElementsByLocalName("text")) {
                val key = textEl.attrByLocalName("for") ?: continue
                val value = textEl.textContent?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                result.putIfAbsent(key, value)
            }
        }
        return result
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
