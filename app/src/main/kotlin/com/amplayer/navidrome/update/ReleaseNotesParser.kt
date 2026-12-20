package com.amplayer.navidrome.update

/**
 * Pure JVM structured block model for GitHub Release markdown notes so Compose renders clean
 * headings, bullets, numbered lists, and stripped inline styling without raw markdown syntax noise.
 */
sealed interface ReleaseNoteBlock {
    data class Heading(val text: String) : ReleaseNoteBlock
    data class Bullet(val text: String) : ReleaseNoteBlock
    data class Numbered(val number: String, val text: String) : ReleaseNoteBlock
    data class Paragraph(val text: String) : ReleaseNoteBlock
}

object ReleaseNotesParser {
    private val HEADING_REGEX = Regex("^#{1,6}\\s+(.+)$")
    private val BULLET_REGEX = Regex("^\\s*[-*•+]\\s+(.+)$")
    private val NUMBERED_REGEX = Regex("^\\s*(\\d+)[.)]\\s+(.+)$")
    private val MARKDOWN_LINK_REGEX = Regex("\\[([^\\]]+)]\\(([^)]+)\\)")
    private val INLINE_CODE_REGEX = Regex("`([^`]+)`")
    private val BOLD_ASTERISK_REGEX = Regex("\\*\\*([^*]+)\\*\\*")
    private val BOLD_UNDERSCORE_REGEX = Regex("__([^_]+)__")
    private val ITALIC_ASTERISK_REGEX = Regex("(?<!\\*)\\*([^*]+)\\*(?!\\*)")
    private val HORIZONTAL_RULE_REGEX = Regex("^[-*_]{3,}$")

    fun parse(rawMarkdown: String?): List<ReleaseNoteBlock> {
        val normalized = rawMarkdown
            ?.replace("\r\n", "\n")
            ?.replace('\r', '\n')
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return emptyList()

        val blocks = mutableListOf<ReleaseNoteBlock>()
        val paragraphBuffer = mutableListOf<String>()

        fun flushParagraph() {
            if (paragraphBuffer.isNotEmpty()) {
                val joined = cleanInlineMarkdown(paragraphBuffer.joinToString(" ").trim())
                if (joined.isNotEmpty()) {
                    blocks += ReleaseNoteBlock.Paragraph(joined)
                }
                paragraphBuffer.clear()
            }
        }

        for (rawLine in normalized.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || HORIZONTAL_RULE_REGEX.matches(line)) {
                flushParagraph()
                continue
            }
            val headingMatch = HEADING_REGEX.matchEntire(line)
            if (headingMatch != null) {
                flushParagraph()
                val text = cleanInlineMarkdown(headingMatch.groupValues[1].trim())
                if (text.isNotEmpty()) {
                    blocks += ReleaseNoteBlock.Heading(text)
                }
                continue
            }
            val bulletMatch = BULLET_REGEX.matchEntire(rawLine)
            if (bulletMatch != null) {
                flushParagraph()
                val text = cleanInlineMarkdown(bulletMatch.groupValues[1].trim())
                if (text.isNotEmpty()) {
                    blocks += ReleaseNoteBlock.Bullet(text)
                }
                continue
            }
            val numberedMatch = NUMBERED_REGEX.matchEntire(rawLine)
            if (numberedMatch != null) {
                flushParagraph()
                val text = cleanInlineMarkdown(numberedMatch.groupValues[2].trim())
                if (text.isNotEmpty()) {
                    blocks += ReleaseNoteBlock.Numbered(
                        number = numberedMatch.groupValues[1],
                        text = text,
                    )
                }
                continue
            }
            paragraphBuffer += line
        }
        flushParagraph()
        return blocks
    }

    internal fun cleanInlineMarkdown(input: String): String {
        var text = input
        text = MARKDOWN_LINK_REGEX.replace(text) { it.groupValues[1] }
        text = INLINE_CODE_REGEX.replace(text) { it.groupValues[1] }
        text = BOLD_ASTERISK_REGEX.replace(text) { it.groupValues[1] }
        text = BOLD_UNDERSCORE_REGEX.replace(text) { it.groupValues[1] }
        text = ITALIC_ASTERISK_REGEX.replace(text) { it.groupValues[1] }
        return text.trim()
    }
}
