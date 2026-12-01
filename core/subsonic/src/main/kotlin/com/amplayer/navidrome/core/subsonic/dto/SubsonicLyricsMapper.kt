package com.amplayer.navidrome.core.subsonic.dto

import com.amplayer.navidrome.core.subsonic.model.SubsonicLegacyLyrics
import com.amplayer.navidrome.core.subsonic.model.SubsonicLyricLine
import com.amplayer.navidrome.core.subsonic.model.SubsonicLyricWord
import com.amplayer.navidrome.core.subsonic.model.SubsonicStructuredLyrics
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

internal object SubsonicLyricsMapper {

    private const val NAVIDROME_BG_AGENT_PREFIX = "__nd_bg__|"

    fun toStructuredLyricsList(dto: LyricsListDto?): ImmutableList<SubsonicStructuredLyrics> {
        if (dto == null || dto.structuredLyrics.isEmpty()) return persistentListOf()
        return dto.structuredLyrics
            .mapNotNull(::toStructuredLyrics)
            .toImmutableList()
    }

    fun toStructuredLyrics(dto: StructuredLyricsDto): SubsonicStructuredLyrics? {
        val agentRoleById = buildAgentRoleMap(dto.agents)
        val cueLinesByIndex = dto.cueLine
            .filter { it.index != null && it.index in dto.line.indices }
            .groupBy { it.index!! }

        val lines = ArrayList<SubsonicLyricLine>(dto.line.size + dto.cueLine.size)
        for (lineIndex in dto.line.indices) {
            val lineDto = dto.line[lineIndex]
            val matchedCueLines = cueLinesByIndex[lineIndex].orEmpty()
            val mappedCueLines = if (matchedCueLines.isNotEmpty()) {
                toCueLyricLines(
                    baseLine = lineDto,
                    cueLines = matchedCueLines,
                    agentRoleById = agentRoleById,
                )
            } else {
                emptyList()
            }

            if (mappedCueLines.isNotEmpty()) {
                lines.addAll(mappedCueLines)
            } else {
                toStructuredLyricLine(lineDto, agentRoleById)?.let(lines::add)
            }
        }

        // Handle standalone cueLine entries when a server omits `line[]` or omits `cueLine.index`.
        val unindexedCueLines = dto.cueLine.filter { it.index == null }
        if (unindexedCueLines.isNotEmpty()) {
            for (cueLine in unindexedCueLines) {
                lines.addAll(
                    toCueLyricLines(
                        baseLine = StructuredLyricLineDto(
                            start = cueLine.start,
                            end = cueLine.end,
                            value = cueLine.value,
                            agent = cueLine.agentId ?: cueLine.agent,
                            role = cueLine.role,
                        ),
                        cueLines = listOf(cueLine),
                        agentRoleById = agentRoleById,
                    ),
                )
            }
        } else if (lines.isEmpty() && dto.line.isEmpty() && dto.cueLine.isNotEmpty()) {
            val grouped = dto.cueLine.groupBy { it.index }
            for ((_, group) in grouped) {
                val first = group.first()
                lines.addAll(
                    toCueLyricLines(
                        baseLine = StructuredLyricLineDto(
                            start = first.start,
                            end = first.end,
                            value = first.value,
                            agent = first.agentId ?: first.agent,
                            role = first.role,
                        ),
                        cueLines = group,
                        agentRoleById = agentRoleById,
                    ),
                )
            }
        }

        if (lines.isEmpty()) return null
        return SubsonicStructuredLyrics(
            displayArtist = dto.displayArtist?.trim()?.takeIf { it.isNotEmpty() },
            displayTitle = dto.displayTitle?.trim()?.takeIf { it.isNotEmpty() },
            lang = dto.lang?.trim()?.takeIf { it.isNotEmpty() },
            offsetMs = dto.offset ?: 0L,
            synced = dto.synced,
            lines = lines.toImmutableList(),
            kind = dto.kind?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    private data class ResolvedCueLine(
        val sortPriority: Int,
        val line: SubsonicLyricLine,
    )

    private fun buildAgentRoleMap(agents: List<StructuredLyricAgentDto>): Map<String, String> {
        if (agents.isEmpty()) return emptyMap()
        val map = LinkedHashMap<String, String>(agents.size)
        var genericPersonIndex = 0
        for (agent in agents) {
            val id = agent.id?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val rawRole = agent.role?.trim()?.takeIf { it.isNotEmpty() }
            val normRole = rawRole?.lowercase().orEmpty()
            val mappedRole = when {
                normRole == "person" || normRole == "other" || normRole.isEmpty() -> {
                    val resolved = when {
                        id.startsWith(NAVIDROME_BG_AGENT_PREFIX, ignoreCase = true) -> "bg"
                        id.equals("v2", ignoreCase = true) -> "secondary"
                        id.equals("v1", ignoreCase = true) -> "main"
                        genericPersonIndex >= 1 -> "secondary"
                        else -> "main"
                    }
                    if (!id.startsWith(NAVIDROME_BG_AGENT_PREFIX, ignoreCase = true)) {
                        genericPersonIndex++
                    }
                    resolved
                }
                else -> rawRole!!
            }
            map[id] = mappedRole
        }
        return map
    }

    private fun toCueLyricLines(
        baseLine: StructuredLyricLineDto,
        cueLines: List<StructuredLyricCueLineDto>,
        agentRoleById: Map<String, String>,
    ): List<SubsonicLyricLine> {
        val baseLineAgent = baseLine.agent?.trim()?.takeIf { it.isNotEmpty() }
            ?: baseLine.role?.trim()?.takeIf { it.isNotEmpty() }

        val resolved = ArrayList<ResolvedCueLine>(cueLines.size)
        val seenAgentKeys = HashSet<String?>()

        for (cueLine in cueLines) {
            val referenceText = cueLine.value ?: baseLine.value
            val words = toCueWords(cueLine.cue, referenceText)
            if (words.none { it.value.isNotBlank() }) continue

            val rawAgentKey = cueLine.agentId?.trim()?.takeIf { it.isNotEmpty() }
                ?: cueLine.agent?.trim()?.takeIf { it.isNotEmpty() }
                ?: cueLine.role?.trim()?.takeIf { it.isNotEmpty() }

            if (!seenAgentKeys.add(rawAgentKey)) continue

            val resolvedAgent = resolveCueLineAgent(
                cueLine = cueLine,
                fallbackLineAgent = baseLineAgent,
                agentRoleById = agentRoleById,
            )
            val lineText = cueLine.value?.takeIf { it.isNotBlank() }
                ?: words.joinToString(separator = "") { it.value }.takeIf { it.isNotBlank() }
                ?: baseLine.value.orEmpty()
            val startMs = cueLine.start?.coerceAtLeast(0L)
                ?: words.firstOrNull()?.startMs
                ?: baseLine.start?.coerceAtLeast(0L)
            val rawEndMs = cueLine.end?.coerceAtLeast(0L)
                ?: words.lastOrNull()?.endMs
                ?: baseLine.end?.coerceAtLeast(0L)
            val endMs = when {
                rawEndMs == null -> null
                startMs != null && rawEndMs < startMs -> startMs
                else -> rawEndMs
            }

            resolved.add(
                ResolvedCueLine(
                    sortPriority = voiceSortPriority(resolvedAgent),
                    line = SubsonicLyricLine(
                        value = lineText,
                        startMs = startMs,
                        endMs = endMs,
                        agent = resolvedAgent,
                        words = words,
                    ),
                ),
            )
        }

        if (resolved.size <= 1) return resolved.map { it.line }
        return resolved.sortedBy { it.sortPriority }.map { it.line }
    }

    private fun resolveCueLineAgent(
        cueLine: StructuredLyricCueLineDto,
        fallbackLineAgent: String?,
        agentRoleById: Map<String, String>,
    ): String? {
        val explicitRole = cueLine.role?.trim()?.takeIf { it.isNotEmpty() }
        val rawAgentId = cueLine.agentId?.trim()?.takeIf { it.isNotEmpty() }
            ?: cueLine.agent?.trim()?.takeIf { it.isNotEmpty() }
        val mappedRole = rawAgentId?.let { agentRoleById[it] }
        if (mappedRole != null) return mappedRole
        if (rawAgentId != null && rawAgentId.startsWith(NAVIDROME_BG_AGENT_PREFIX, ignoreCase = true)) {
            return "bg"
        }
        return explicitRole ?: rawAgentId ?: fallbackLineAgent
    }

    private fun voiceSortPriority(resolvedAgent: String?): Int {
        val norm = resolvedAgent?.trim()?.lowercase().orEmpty()
        return when {
            norm == "x-bg" || norm == "bg" || norm == "background" || norm.startsWith(NAVIDROME_BG_AGENT_PREFIX) -> 2
            norm == "v2" || norm == "secondary" || norm == "duet" || norm == "voice" || norm == "group" || norm == "chorus" -> 1
            else -> 0
        }
    }

    private fun toCueWords(
        cues: List<StructuredLyricCueDto>,
        referenceText: String?,
    ): ImmutableList<SubsonicLyricWord> {
        if (cues.isEmpty()) return persistentListOf()
        val lineBytes = referenceText?.toByteArray(Charsets.UTF_8)
        val usesExclusiveByteEnd = detectExclusiveByteEnd(cues, lineBytes)
        val nonEmptyCues = ArrayList<Pair<StructuredLyricCueDto, String>>(cues.size)
        for (i in cues.indices) {
            val cue = cues[i]
            val explicitText = (cue.value ?: cue.text)?.takeIf { it.isNotEmpty() }
            val text = explicitText ?: sliceCueTextFromBytes(
                lineBytes = lineBytes,
                cue = cue,
                usesExclusiveByteEnd = usesExclusiveByteEnd,
            )?.takeIf { it.isNotEmpty() } ?: continue
            nonEmptyCues.add(cue to text)
        }
        if (nonEmptyCues.isEmpty()) return persistentListOf()

        val result = ArrayList<SubsonicLyricWord>(nonEmptyCues.size)
        for (i in nonEmptyCues.indices) {
            val (cue, rawText) = nonEmptyCues[i]
            val nextPair = nonEmptyCues.getOrNull(i + 1)
            val textWithGapSpace = if (
                lineBytes != null &&
                nextPair != null &&
                !rawText.endsWith(" ") &&
                !rawText.endsWith("\t") &&
                !nextPair.second.startsWith(" ") &&
                !nextPair.second.startsWith("\t") &&
                hasWhitespaceGap(
                    lineBytes = lineBytes,
                    currentCue = cue,
                    currentText = rawText,
                    nextCue = nextPair.first,
                    usesExclusiveByteEnd = usesExclusiveByteEnd,
                )
            ) {
                "$rawText "
            } else {
                rawText
            }

            val startMs = cue.start?.coerceAtLeast(0L)
            val rawEndMs = cue.end?.coerceAtLeast(0L)
            val endMs = when {
                rawEndMs == null -> null
                startMs != null && rawEndMs < startMs -> startMs
                else -> rawEndMs
            }
            result.add(
                SubsonicLyricWord(
                    value = textWithGapSpace,
                    startMs = startMs,
                    endMs = endMs,
                ),
            )
        }
        return result.toImmutableList()
    }

    private fun detectExclusiveByteEnd(
        cues: List<StructuredLyricCueDto>,
        lineBytes: ByteArray?,
    ): Boolean {
        if (lineBytes == null || lineBytes.isEmpty()) return false
        for (cue in cues) {
            val s = cue.byteStart ?: continue
            val e = cue.byteEnd ?: continue
            // If explicit text is present, compare exact UTF-8 byte length directly.
            val explicit = (cue.value ?: cue.text)?.takeIf { it.isNotEmpty() }
            if (explicit != null) {
                val len = explicit.toByteArray(Charsets.UTF_8).size
                if (e - s == len) return true
                if (e - s + 1 == len) return false
            }
            if (e == lineBytes.size && e > s) return true
            if (s == e) return false
        }
        for (i in 0 until cues.lastIndex) {
            val curStart = cues[i].byteStart ?: continue
            val curEnd = cues[i].byteEnd ?: continue
            val nextStart = cues[i + 1].byteStart ?: continue
            if (curEnd > curStart && curEnd == nextStart) return true
        }
        return false
    }

    private fun sliceCueTextFromBytes(
        lineBytes: ByteArray?,
        cue: StructuredLyricCueDto,
        usesExclusiveByteEnd: Boolean,
    ): String? {
        if (lineBytes == null || lineBytes.isEmpty()) return null
        val byteStart = cue.byteStart ?: return null
        val byteEnd = cue.byteEnd ?: return null
        if (byteStart < 0 || byteStart >= lineBytes.size || byteEnd < byteStart) return null

        val exclusiveEnd = if (usesExclusiveByteEnd) {
            byteEnd.coerceIn(byteStart, lineBytes.size)
        } else {
            var candidate = (byteEnd + 1).coerceAtMost(lineBytes.size)
            // Ensure we never split a multi-byte UTF-8 sequence when byteEnd points to its lead byte.
            while (candidate < lineBytes.size && (lineBytes[candidate].toInt() and 0xC0) == 0x80) {
                candidate++
            }
            candidate.coerceIn(byteStart, lineBytes.size)
        }
        if (exclusiveEnd <= byteStart) return null
        return String(lineBytes, byteStart, exclusiveEnd - byteStart, Charsets.UTF_8)
    }

    private fun hasWhitespaceGap(
        lineBytes: ByteArray,
        currentCue: StructuredLyricCueDto,
        currentText: String,
        nextCue: StructuredLyricCueDto,
        usesExclusiveByteEnd: Boolean,
    ): Boolean {
        val byteStart = currentCue.byteStart ?: return false
        val byteEnd = currentCue.byteEnd ?: return false
        val nextByteStart = nextCue.byteStart ?: return false
        if (byteStart < 0 || byteEnd < byteStart || nextByteStart <= byteStart) return false

        val textByteLen = currentText.toByteArray(Charsets.UTF_8).size
        val gapStart = when {
            usesExclusiveByteEnd && byteEnd - byteStart == textByteLen -> byteEnd
            !usesExclusiveByteEnd && byteEnd - byteStart + 1 == textByteLen -> byteEnd + 1
            byteEnd - byteStart == textByteLen -> byteEnd
            byteEnd - byteStart + 1 == textByteLen -> byteEnd + 1
            else -> return false
        }
        if (gapStart >= nextByteStart || gapStart < 0 || nextByteStart > lineBytes.size) return false
        val gap = String(lineBytes, gapStart, nextByteStart - gapStart, Charsets.UTF_8)
        return gap.any { it.isWhitespace() || Character.isSpaceChar(it) }
    }

    private fun toStructuredLyricLine(
        dto: StructuredLyricLineDto,
        agentRoleById: Map<String, String> = emptyMap(),
    ): SubsonicLyricLine? {
        val rawSegments = if (dto.words.isNotEmpty()) dto.words else dto.syllables
        val words = rawSegments.mapNotNull(::toStructuredLyricWord).toImmutableList()
        val lineText = dto.value ?: words.takeIf { it.isNotEmpty() }?.joinToString(separator = "") { it.value }
        val startMs = dto.start?.coerceAtLeast(0L) ?: words.firstOrNull()?.startMs
        val rawEndMs = dto.end?.coerceAtLeast(0L) ?: words.lastOrNull()?.endMs
        val endMs = when {
            rawEndMs == null -> null
            startMs != null && rawEndMs < startMs -> startMs
            else -> rawEndMs
        }
        val rawAgent = dto.agent?.trim()?.takeIf { it.isNotEmpty() }
        val agent = rawAgent?.let { agentRoleById[it] ?: it }
            ?: dto.role?.trim()?.takeIf { it.isNotEmpty() }

        if (lineText == null && startMs == null && words.isEmpty()) return null
        return SubsonicLyricLine(
            value = lineText.orEmpty(),
            startMs = startMs,
            endMs = endMs,
            agent = agent,
            words = words,
        )
    }

    private fun toStructuredLyricWord(dto: StructuredLyricWordDto): SubsonicLyricWord? {
        val text = dto.value ?: dto.text ?: return null
        if (text.isEmpty()) return null
        val startMs = dto.start?.coerceAtLeast(0L)
        val rawEndMs = dto.end?.coerceAtLeast(0L)
        val endMs = when {
            rawEndMs == null -> null
            startMs != null && rawEndMs < startMs -> startMs
            else -> rawEndMs
        }
        return SubsonicLyricWord(
            value = text,
            startMs = startMs,
            endMs = endMs,
        )
    }

    fun toLegacyLyrics(dto: LegacyLyricsDto?): SubsonicLegacyLyrics? {
        val text = dto?.value?.takeIf { it.isNotBlank() } ?: return null
        return SubsonicLegacyLyrics(
            artist = dto.artist?.trim()?.takeIf { it.isNotEmpty() },
            title = dto.title?.trim()?.takeIf { it.isNotEmpty() },
            value = text,
        )
    }
}
