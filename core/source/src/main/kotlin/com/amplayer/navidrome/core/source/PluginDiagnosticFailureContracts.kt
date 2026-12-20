package com.amplayer.navidrome.core.source

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlinx.serialization.Serializable

/**
 * Secret-free structured summary of the latest DRM or playback failure, retained independently
 * of the rolling log ring buffer so diagnostic exports never lose root-cause context.
 *
 * Nullable MediaDrm integer fields explicitly distinguish missing values (`null` -> `absent`)
 * from explicit zero values (`0`). [sessionSecurityLevel] records ONLY the level read from an
 * opened session (`L1`, `L3`, etc.) or explicit non-capability sentinels
 * ([SECURITY_LEVEL_SESSION_NOT_OPENED], [SECURITY_LEVEL_READ_FAILED]).
 */
@Serializable
data class PluginDiagnosticFailureSummary(
    val timestampEpochMs: Long,
    val pluginId: String? = null,
    val correlationId: String? = null,
    val phase: String,
    val failureKind: String,
    val media3ErrorCode: Int? = null,
    val media3ErrorCodeName: String? = null,
    val drmScheme: String? = null,
    val sessionSecurityLevel: String? = null,
    val failureStage: String? = null,
    val stageSequence: List<String> = emptyList(),
    val mediaDrmDiagnosticInfo: String? = null,
    val mediaDrmErrorCode: Int? = null,
    val mediaDrmVendorError: Int? = null,
    val mediaDrmOemError: Int? = null,
    val mediaDrmErrorContext: Int? = null,
    val mediaDrmIsTransient: Boolean? = null,
    val redactedStackFrames: List<String> = emptyList(),
    val summaryMessage: String,
) {
    /**
     * Returns a privacy-redacted, length-bounded copy safe for memory storage, disk persistence,
     * and exported `.log` reports.
     */
    fun sanitized(): PluginDiagnosticFailureSummary = copy(
        pluginId = pluginId?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_SHORT_CHARS),
        correlationId = correlationId?.trim()?.takeIf { it.isNotEmpty() }?.let {
            sanitizeInline(it, MAX_SHORT_CHARS)
        },
        phase = sanitizeInline(phase, MAX_SHORT_CHARS) ?: "PLAYBACK",
        failureKind = sanitizeInline(failureKind, MAX_SHORT_CHARS) ?: "UNKNOWN",
        media3ErrorCodeName = media3ErrorCodeName?.let { sanitizeInline(it, MAX_SHORT_CHARS) },
        drmScheme = drmScheme?.let { sanitizeInline(it, MAX_SHORT_CHARS) },
        sessionSecurityLevel = sessionSecurityLevel?.let { sanitizeInline(it, MAX_SHORT_CHARS) },
        failureStage = failureStage?.let { sanitizeInline(it, MAX_SHORT_CHARS) },
        stageSequence = stageSequence
            .mapNotNull { sanitizeInline(it, MAX_STAGE_STEP_CHARS) }
            .take(MAX_STAGE_STEPS),
        mediaDrmDiagnosticInfo = mediaDrmDiagnosticInfo?.let { sanitizeInline(it, MAX_DIAG_INFO_CHARS) },
        redactedStackFrames = redactedStackFrames
            .mapNotNull { sanitizeInline(it, MAX_FRAME_CHARS) }
            .take(MAX_STACK_FRAMES),
        summaryMessage = sanitizeInline(summaryMessage, MAX_SUMMARY_CHARS) ?: "Playback failure",
    )

    companion object {
        const val SECURITY_LEVEL_SESSION_NOT_OPENED: String = "session_not_opened"
        const val SECURITY_LEVEL_READ_FAILED: String = "read_failed"

        private const val MAX_SHORT_CHARS: Int = 96
        private const val MAX_STAGE_STEP_CHARS: Int = 160
        private const val MAX_STAGE_STEPS: Int = 24
        private const val MAX_DIAG_INFO_CHARS: Int = 512
        private const val MAX_FRAME_CHARS: Int = 200
        private const val MAX_STACK_FRAMES: Int = 12
        private const val MAX_SUMMARY_CHARS: Int = 512

        internal fun sanitizeInline(raw: String, maxChars: Int): String? {
            val redacted = PluginDiagnosticRedactor.redactText(raw)
                .replace('\r', ' ')
                .replace('\n', ' ')
                .trim()
            if (redacted.isEmpty()) return null
            return if (redacted.length <= maxChars) {
                redacted
            } else {
                redacted.take((maxChars - TRUNCATED_SUFFIX.length).coerceAtLeast(1)) + TRUNCATED_SUFFIX
            }
        }

        private const val TRUNCATED_SUFFIX: String = "...[truncated]"
    }
}

/**
 * Pure-JVM formatter for the `[Latest DRM & Playback Failure]` section and record-atomic,
 * failure-anchored timeline windowing with explicit `[TRUNCATED: ...]` markers.
 */
internal object PluginDiagnosticFailureFormatter {

    const val DEFAULT_MAX_TIMELINE_BYTES: Int = 768 * 1024 // 768 KiB (~1,500 realistic entries, aligned with 1 MiB JSONL cap)
    private const val FAILURE_WINDOW_BUDGET_NUMERATOR: Int = 4
    private const val FAILURE_WINDOW_BUDGET_DENOMINATOR: Int = 5
    private const val ANCHOR_PRIORITY_WINDOW_MS: Long = 30_000L
    private val UTC_FORMATTER: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT

    fun appendLatestFailureSection(
        out: StringBuilder,
        summary: PluginDiagnosticFailureSummary,
    ) {
        val safe = summary.sanitized()
        val ts = formatUtc(safe.timestampEpochMs)
        out.appendLine("[Latest DRM & Playback Failure]")
        out.appendLine("TimestampUTC: $ts")
        out.appendLine("PluginId: ${safe.pluginId ?: "-"}")
        if (safe.correlationId != null) {
            out.appendLine("CorrelationId: ${safe.correlationId}")
        }
        out.appendLine("Phase: ${safe.phase} | Kind: ${safe.failureKind}")
        if (safe.media3ErrorCode != null || safe.media3ErrorCodeName != null) {
            val codeStr = safe.media3ErrorCode?.toString() ?: "absent"
            val nameStr = safe.media3ErrorCodeName?.let { " ($it)" }.orEmpty()
            out.appendLine("Media3Error: $codeStr$nameStr")
        }
        if (safe.drmScheme != null) {
            out.appendLine("DrmScheme: ${safe.drmScheme}")
        }
        if (safe.sessionSecurityLevel != null) {
            out.appendLine("SessionSecurityLevel: ${safe.sessionSecurityLevel}")
        }
        if (safe.failureStage != null) {
            out.appendLine("FailureStage: ${safe.failureStage}")
        }
        if (safe.stageSequence.isNotEmpty()) {
            out.appendLine("StageSequence: ${safe.stageSequence.joinToString(" -> ")}")
        }
        if (safe.mediaDrmDiagnosticInfo != null) {
            out.appendLine("MediaDrmDiagnosticInfo: ${safe.mediaDrmDiagnosticInfo}")
        }
        val hasMediaDrmCodes = safe.mediaDrmDiagnosticInfo != null ||
            safe.mediaDrmErrorCode != null ||
            safe.mediaDrmVendorError != null ||
            safe.mediaDrmOemError != null ||
            safe.mediaDrmErrorContext != null ||
            safe.mediaDrmIsTransient != null
        if (hasMediaDrmCodes) {
            out.appendLine(
                "MediaDrmCodes: errorCode=${safe.mediaDrmErrorCode ?: "absent"}, " +
                    "vendorError=${safe.mediaDrmVendorError ?: "absent"}, " +
                    "oemError=${safe.mediaDrmOemError ?: "absent"}, " +
                    "errorContext=${safe.mediaDrmErrorContext ?: "absent"}, " +
                    "isTransient=${safe.mediaDrmIsTransient ?: "absent"}",
            )
        }
        out.appendLine("Summary: ${safe.summaryMessage}")
        if (safe.redactedStackFrames.isNotEmpty()) {
            out.appendLine("StackFrames (${safe.redactedStackFrames.size}):")
            for (frame in safe.redactedStackFrames) {
                out.appendLine("  at $frame")
            }
        }
        out.appendLine()
    }

    fun appendTimelineSection(
        out: StringBuilder,
        filteredEntries: List<PluginDiagnosticLogEntry>,
        latestFailure: PluginDiagnosticFailureSummary?,
        totalRecordedEntries: Int?,
        maxTimelineBytes: Int,
    ) {
        val effectiveTotal = maxOf(filteredEntries.size, totalRecordedEntries ?: filteredEntries.size)
        val ringDropped = (effectiveTotal - filteredEntries.size).coerceAtLeast(0)
        out.appendLine("[Diagnostic Log Timeline (${filteredEntries.size} entries)]")
        if (filteredEntries.isEmpty()) {
            if (ringDropped > 0) {
                out.appendLine("TimelineCoverage: showing 0 of $effectiveTotal entries (truncated=true)")
                out.appendLine("... [TRUNCATED: omitted $ringDropped older entries evicted from ring buffer] ...")
            } else {
                out.appendLine("(no diagnostic log entries recorded)")
            }
            return
        }

        val formattedLines = ArrayList<FormattedTimelineLine>(filteredEntries.size)
        var totalFormattedBytes = 0L
        for (entry in filteredEntries) {
            val line = formatTimelineLine(entry)
            val byteLen = line.toByteArray(Charsets.UTF_8).size + 1 // +1 for '\n'
            formattedLines.add(FormattedTimelineLine(entry = entry, line = line, byteLen = byteLen))
            totalFormattedBytes += byteLen
        }

        val effectiveBudget = maxTimelineBytes.coerceAtLeast(1)
        if (totalFormattedBytes <= effectiveBudget) {
            val truncated = ringDropped > 0
            out.appendLine(
                "TimelineCoverage: showing ${filteredEntries.size} of $effectiveTotal entries (truncated=$truncated)",
            )
            if (ringDropped > 0) {
                out.appendLine("... [TRUNCATED: omitted $ringDropped older entries evicted from ring buffer] ...")
            }
            for (item in formattedLines) {
                out.appendLine(item.line)
            }
            return
        }

        val anchor = resolveAnchor(filteredEntries, latestFailure?.timestampEpochMs)
        val selection = selectRecordAtomicWindow(
            lines = formattedLines,
            anchorIdx = anchor.index,
            maxBytes = effectiveBudget,
        )
        val anchorUtc = formatUtc(anchor.timestampEpochMs)
        val shownCount = selection.selectedIndices.size
        out.appendLine(
            "TimelineCoverage: showing $shownCount of $effectiveTotal entries " +
                "(budget=${effectiveBudget}B, anchor=$anchorUtc, truncated=true)",
        )

        val indices = selection.selectedIndices
        if (indices.isEmpty()) {
            out.appendLine("... [TRUNCATED: omitted $effectiveTotal entries due to timeline byte budget] ...")
            return
        }

        val omittedBeforeFirst = ringDropped + indices.first()
        if (omittedBeforeFirst > 0) {
            out.appendLine(
                "... [TRUNCATED: omitted $omittedBeforeFirst older entries before failure window @ $anchorUtc] ...",
            )
        }

        var prevIdx = -1
        for (idx in indices) {
            if (prevIdx >= 0 && idx > prevIdx + 1) {
                val gap = idx - prevIdx - 1
                out.appendLine(
                    "... [TRUNCATED: omitted $gap entries between failure window and recent tail] ...",
                )
            }
            out.appendLine(formattedLines[idx].line)
            prevIdx = idx
        }

        val omittedAfterLast = (formattedLines.lastIndex - indices.last()).coerceAtLeast(0)
        if (omittedAfterLast > 0) {
            out.appendLine(
                "... [TRUNCATED: omitted $omittedAfterLast newer entries after failure window @ $anchorUtc] ...",
            )
        }
    }

    private data class FormattedTimelineLine(
        val entry: PluginDiagnosticLogEntry,
        val line: String,
        val byteLen: Int,
    )

    private data class TimelineSelection(
        val selectedIndices: List<Int>,
    )

    private data class TimelineAnchor(
        val index: Int,
        val timestampEpochMs: Long,
    )

    private fun resolveAnchor(
        entries: List<PluginDiagnosticLogEntry>,
        failureTimestampMs: Long?,
    ): TimelineAnchor {
        if (failureTimestampMs != null) {
            var bestPriorityIdx = -1
            var bestPriorityDelta = Long.MAX_VALUE
            var bestAnyIdx = entries.lastIndex
            var bestAnyDelta = Long.MAX_VALUE
            var minEntryTs = Long.MAX_VALUE
            var maxEntryTs = Long.MIN_VALUE
            for (i in entries.indices) {
                val e = entries[i]
                if (e.timestampEpochMs < minEntryTs) minEntryTs = e.timestampEpochMs
                if (e.timestampEpochMs > maxEntryTs) maxEntryTs = e.timestampEpochMs
                val delta = abs(e.timestampEpochMs - failureTimestampMs)
                if (delta <= bestAnyDelta) {
                    bestAnyDelta = delta
                    bestAnyIdx = i
                }
                val isFailureRelated = (e.category == PluginLogCategory.DRM || e.category == PluginLogCategory.PLAYBACK) &&
                    (e.level == PluginLogLevel.ERROR || e.level == PluginLogLevel.WARN)
                if (isFailureRelated && delta <= ANCHOR_PRIORITY_WINDOW_MS && delta <= bestPriorityDelta) {
                    bestPriorityDelta = delta
                    bestPriorityIdx = i
                }
            }
            if (bestPriorityIdx >= 0) {
                return TimelineAnchor(index = bestPriorityIdx, timestampEpochMs = failureTimestampMs)
            }
            // Only anchor on latestFailure when its timestamp still falls within (or near) the
            // retained timeline span; if the failure was already evicted from the ring buffer,
            // its details stay in [Latest DRM & Playback Failure] and timeline anchoring falls
            // through to the most recent retained ERROR instead of pinning to entries[0].
            val withinRetainedSpan = failureTimestampMs >= minEntryTs - ANCHOR_PRIORITY_WINDOW_MS &&
                failureTimestampMs <= maxEntryTs + ANCHOR_PRIORITY_WINDOW_MS
            if (withinRetainedSpan) {
                return TimelineAnchor(index = bestAnyIdx, timestampEpochMs = failureTimestampMs)
            }
        }

        for (i in entries.lastIndex downTo 0) {
            if (entries[i].level == PluginLogLevel.ERROR) {
                return TimelineAnchor(index = i, timestampEpochMs = entries[i].timestampEpochMs)
            }
        }
        return TimelineAnchor(
            index = entries.lastIndex,
            timestampEpochMs = entries.last().timestampEpochMs,
        )
    }

    private fun selectRecordAtomicWindow(
        lines: List<FormattedTimelineLine>,
        anchorIdx: Int,
        maxBytes: Int,
    ): TimelineSelection {
        val selected = BooleanArray(lines.size)
        var usedBytes = 0

        // Always retain the anchor record itself (complete, never sliced mid-record).
        selected[anchorIdx] = true
        usedBytes += lines[anchorIdx].byteLen

        // Reserve up to 80% of budget for records immediately surrounding the failure timestamp
        // (2:1 pre-failure bias so setup/stage sequence leading into the crash is preserved).
        val failureBudget = maxOf(
            usedBytes,
            (maxBytes.toLong() * FAILURE_WINDOW_BUDGET_NUMERATOR / FAILURE_WINDOW_BUDGET_DENOMINATOR).toInt(),
        )
        var left = anchorIdx - 1
        var right = anchorIdx + 1
        var backBias = 0
        while (usedBytes < failureBudget && (left >= 0 || right < lines.size)) {
            val pickLeft = when {
                left < 0 -> false
                right >= lines.size -> true
                else -> backBias < 2
            }
            if (pickLeft) {
                val cost = lines[left].byteLen
                if (usedBytes + cost <= failureBudget) {
                    selected[left] = true
                    usedBytes += cost
                    left--
                    backBias = (backBias + 1) % 3
                } else {
                    left = -1
                }
            } else {
                val cost = lines[right].byteLen
                if (usedBytes + cost <= failureBudget) {
                    selected[right] = true
                    usedBytes += cost
                    right++
                    backBias = (backBias + 1) % 3
                } else {
                    right = lines.size
                }
            }
        }

        // Fill remaining budget with newest tail records so post-failure recovery/state is visible.
        var tail = lines.lastIndex
        while (tail >= 0 && usedBytes < maxBytes) {
            if (selected[tail]) {
                tail--
                continue
            }
            val cost = lines[tail].byteLen
            if (usedBytes + cost > maxBytes) break
            selected[tail] = true
            usedBytes += cost
            tail--
        }

        // If budget still remains (e.g. failure was already at tail), expand backward further.
        var backFill = anchorIdx - 1
        while (backFill >= 0 && usedBytes < maxBytes) {
            if (selected[backFill]) {
                backFill--
                continue
            }
            val cost = lines[backFill].byteLen
            if (usedBytes + cost > maxBytes) break
            selected[backFill] = true
            usedBytes += cost
            backFill--
        }

        val ordered = ArrayList<Int>()
        for (i in selected.indices) {
            if (selected[i]) ordered.add(i)
        }
        return TimelineSelection(selectedIndices = ordered)
    }

    private fun formatTimelineLine(entry: PluginDiagnosticLogEntry): String {
        val ts = formatUtc(entry.timestampEpochMs)
        val pluginTag = entry.pluginId?.takeIf { it.isNotBlank() } ?: "-"
        val safeMsg = sanitizeSingleLine(PluginDiagnosticRedactor.redactText(entry.message))
        val safeDetail = entry.detail?.takeIf { it.isNotBlank() }?.let {
            sanitizeSingleLine(PluginDiagnosticRedactor.redactText(it))
        }
        return buildString {
            append("[$ts] [${entry.level.name}] [${entry.category.name}] [$pluginTag] ${entry.event}: $safeMsg")
            if (safeDetail != null) {
                append(" | ")
                append(safeDetail)
            }
        }
    }

    private fun formatUtc(epochMs: Long): String =
        UTC_FORMATTER.format(Instant.ofEpochMilli(epochMs).atOffset(ZoneOffset.UTC))

    private fun sanitizeSingleLine(raw: String): String =
        raw.replace('\r', ' ').replace('\n', ' ').trim()
}
