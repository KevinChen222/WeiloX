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
    private val RELEASE_TITLE_BOILERPLATE_REGEX = Regex(
        "^#{1,3}\\s+WeiloX\\s+v?[0-9A-Za-z._-]+(?:\\s*\\([^)]*\\))?\\s*$",
        RegexOption.IGNORE_CASE,
    )
    private val RELEASE_APK_BOILERPLATE_REGEX = Regex(
        "^Release\\s+APKs\\s+only\\b.*$",
        RegexOption.IGNORE_CASE,
    )
    private val CHECKSUMS_HEADING_REGEX = Regex(
        "^(#{1,6})\\s+SHA-?256\\s+Checksums?\\b.*$",
        RegexOption.IGNORE_CASE,
    )
    // CI template wraps release notes under "### 更新内容" which duplicates the dialog section header.
    private val CI_CHANGELOG_HEADING_REGEX = Regex("^#{1,3}\\s+\u66F4\u65B0\u5185\u5BB9\\s*$")
    private val FENCE_DELIMITER_REGEX = Regex("^(```|~~~).*$")

    /**
     * Strips CI-generated GitHub Release boilerplate (title banner, APK packaging note, duplicate
     * changelog heading, and the SHA-256 Checksums section with its fenced block) so only
     * user-facing release notes remain for in-app presentation.
     */
    fun extractUserFacingNotes(rawMarkdown: String?): String {
        val normalized = rawMarkdown
            ?.replace("\r\n", "\n")
            ?.replace('\r', '\n')
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return ""

        val keptLines = mutableListOf<String>()
        var checksumHeadingLevel: Int? = null
        var inChecksumFence = false
        var seenContentLine = false

        for (rawLine in normalized.lineSequence()) {
            val trimmed = rawLine.trim()

            if (checksumHeadingLevel != null) {
                if (FENCE_DELIMITER_REGEX.matches(trimmed)) {
                    inChecksumFence = !inChecksumFence
                    continue
                }
                if (inChecksumFence) continue
                val headingPrefix = trimmed.takeWhile { it == '#' }
                val isSectionEndHeading = headingPrefix.isNotEmpty() &&
                    headingPrefix.length <= checksumHeadingLevel &&
                    HEADING_REGEX.matches(trimmed) &&
                    !CHECKSUMS_HEADING_REGEX.matches(trimmed)
                if (!isSectionEndHeading) {
                    continue
                }
                checksumHeadingLevel = null
            }

            val checksumHeadingMatch = CHECKSUMS_HEADING_REGEX.matchEntire(trimmed)
            if (checksumHeadingMatch != null) {
                checksumHeadingLevel = checksumHeadingMatch.groupValues[1].length
                inChecksumFence = false
                continue
            }

            if (RELEASE_TITLE_BOILERPLATE_REGEX.matches(trimmed) ||
                RELEASE_APK_BOILERPLATE_REGEX.matches(trimmed)
            ) {
                continue
            }

            if (!seenContentLine && CI_CHANGELOG_HEADING_REGEX.matches(trimmed)) {
                continue
            }

            if (trimmed.isNotEmpty()) {
                seenContentLine = true
            }
            keptLines += rawLine.trimEnd()
        }

        return keptLines.joinToString("\n").trim()
    }

    fun parse(rawMarkdown: String?): List<ReleaseNoteBlock> {
        val normalized = extractUserFacingNotes(rawMarkdown).takeIf { it.isNotEmpty() }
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
