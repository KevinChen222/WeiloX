package com.amplayer.navidrome.hygiene

import java.io.File

internal enum class BaselineKind(
    val fileName: String,
    val defaultThreshold: Int,
    val metricLabel: String,
) {
    FILE_LINE_COUNT("file-line-count-baseline.txt", 500, "file line count"),
    COMPOSABLE_PARAM_COUNT("composable-param-count-baseline.txt", 15, "@Composable parameter count"),
    COROUTINE_CANCELLATION("coroutine-cancellation-baseline.txt", 0, "coroutine CancellationException swallowing"),
    DEAD_CODE_SUPPRESS("dead-code-suppress-baseline.txt", 0, "dead-code @Suppress"),
    GHOST_DOC_REFS("ghost-doc-refs-baseline.txt", 0, "ghost Markdown comment reference"),
    ;

    fun baselineFile(repoRoot: File): File = File(repoRoot, "app/src/test/resources/hygiene/$fileName")
}

internal enum class BaselineAction {
    REJECT_NEW_VIOLATION,
    REJECT_REGRESSION,
    TIGHTEN_VALUE,
    REMOVE_ENTRY,
    MANUAL_REVIEW_REQUIRED,
    FIX_BASELINE_FORMAT,
    FIX_SCAN_ERROR,
}

internal sealed interface BaselineLine {
    val lineNumber: Int
    val rawText: String

    data class Trivia(
        override val lineNumber: Int,
        override val rawText: String,
    ) : BaselineLine

    data class Entry(
        override val lineNumber: Int,
        override val rawText: String,
        val key: String,
        val value: Int,
    ) : BaselineLine

    data class Invalid(
        override val lineNumber: Int,
        override val rawText: String,
        val reason: String,
    ) : BaselineLine
}

internal data class BaselineFormatError(
    val sourceName: String,
    val lineNumber: Int,
    val rawLine: String,
    val reason: String,
    val action: BaselineAction = BaselineAction.FIX_BASELINE_FORMAT,
)

internal data class ParsedBaseline(
    val sourceName: String,
    val lines: List<BaselineLine>,
    val entries: Map<String, Int>,
    val formatErrors: List<BaselineFormatError>,
) {
    val isValid: Boolean get() = formatErrors.isEmpty()
}

internal data class BaselineEntryDiff(
    val key: String,
    val oldValue: Int?,
    val newValue: Int?,
    val action: BaselineAction,
    val detail: String,
)

internal data class BaselineScanError(
    val path: String,
    val reason: String,
    val action: BaselineAction = BaselineAction.FIX_SCAN_ERROR,
)

internal data class BaselineComparisonReport(
    val kind: BaselineKind,
    val defaultThreshold: Int,
    val added: List<BaselineEntryDiff> = emptyList(),
    val increased: List<BaselineEntryDiff> = emptyList(),
    val tightenable: List<BaselineEntryDiff> = emptyList(),
    val obsolete: List<BaselineEntryDiff> = emptyList(),
    val manualReview: List<BaselineEntryDiff> = emptyList(),
    val formatErrors: List<BaselineFormatError> = emptyList(),
    val scanErrors: List<BaselineScanError> = emptyList(),
) {
    val hasViolations: Boolean
        get() = added.isNotEmpty() || increased.isNotEmpty()

    val hasTighteningDrift: Boolean
        get() = tightenable.isNotEmpty() || obsolete.isNotEmpty()

    val hasBlockingIssues: Boolean
        get() = scanErrors.isNotEmpty() ||
            formatErrors.isNotEmpty() ||
            added.isNotEmpty() ||
            increased.isNotEmpty() ||
            tightenable.isNotEmpty() ||
            obsolete.isNotEmpty() ||
            manualReview.isNotEmpty()

    val canAutoTighten: Boolean
        get() = scanErrors.isEmpty() &&
            formatErrors.isEmpty() &&
            added.isEmpty() &&
            increased.isEmpty() &&
            manualReview.isEmpty()

    fun formatSummary(): String {
        val parts = mutableListOf<String>()
        if (scanErrors.isNotEmpty()) {
            parts += "Scan errors (${scanErrors.size}):\n" +
                scanErrors.joinToString("\n") { "  [${it.action}] ${it.path} — ${it.reason}" }
        }
        if (formatErrors.isNotEmpty()) {
            parts += "Baseline format errors (${formatErrors.size}):\n" +
                formatErrors.joinToString("\n") {
                    "  [${it.action}] ${it.sourceName}:${it.lineNumber} — ${it.reason}: '${it.rawLine}'"
                }
        }
        if (added.isNotEmpty()) {
            parts += "New violations (${added.size}):\n" +
                added.joinToString("\n") { formatDiffLine(it) }
        }
        if (increased.isNotEmpty()) {
            parts += "Regressions (${increased.size}):\n" +
                increased.joinToString("\n") { formatDiffLine(it) }
        }
        if (manualReview.isNotEmpty()) {
            parts += "Manual review required (${manualReview.size}):\n" +
                manualReview.joinToString("\n") { formatDiffLine(it) }
        }
        if (tightenable.isNotEmpty()) {
            parts += "Tightenable stale baselines (${tightenable.size}):\n" +
                tightenable.joinToString("\n") { formatDiffLine(it) }
        }
        if (obsolete.isNotEmpty()) {
            parts += "Obsolete baseline entries (${obsolete.size}):\n" +
                obsolete.joinToString("\n") { formatDiffLine(it) }
        }
        return if (parts.isEmpty()) {
            "${kind.fileName}: clean (0 issues)"
        } else {
            "${kind.fileName} (${kind.metricLabel}, threshold=${defaultThreshold}):\n" +
                parts.joinToString("\n")
        }
    }

    private fun formatDiffLine(diff: BaselineEntryDiff): String {
        val oldLabel = diff.oldValue?.toString() ?: "none"
        val newLabel = diff.newValue?.toString() ?: "none"
        return "  [${diff.action}] ${diff.key} (old=$oldLabel, new=$newLabel) — ${diff.detail}"
    }
}

internal data class CollectedMetrics(
    val kind: BaselineKind,
    val scannedFileCount: Int,
    val values: Map<String, Int> = emptyMap(),
    val detailsByKey: Map<String, String> = emptyMap(),
    val composables: List<ComposableParamInfo> = emptyList(),
    val scanErrors: List<BaselineScanError> = emptyList(),
)

internal enum class TightenStatus {
    NO_CHANGES,
    PREVIEW_READY,
    APPLIED,
    REFUSED,
}

internal data class TightenPreview(
    val kind: BaselineKind,
    val baselineFile: File,
    val report: BaselineComparisonReport,
    val canApply: Boolean,
    val hasChanges: Boolean,
    val renderedContent: String?,
    val refusalReasons: List<String>,
) {
    fun formatPreview(): String = buildString {
        appendLine("=== ${kind.fileName} ===")
        appendLine("canApply=$canApply, hasChanges=$hasChanges")
        if (refusalReasons.isNotEmpty()) {
            appendLine("refusalReasons:")
            refusalReasons.forEach { appendLine("  - $it") }
        }
        appendLine(report.formatSummary())
    }.trimEnd()
}

internal data class TightenOutcome(
    val kind: BaselineKind,
    val baselineFile: File,
    val status: TightenStatus,
    val report: BaselineComparisonReport,
    val changed: Boolean,
    val refusalReasons: List<String>,
)

/**
 * Strict parser for `<key>=<non-negative-int>` baseline files.
 * Preserves comments, blank lines, valid Unicode paths, and `#N` (`N >= 2`) overload suffixes
 * while rejecting duplicates, negative or non-integer values, and malformed keys.
 */
internal object HygieneBaselineParser {

    private val NEGATIVE_INT_REGEX = Regex("^-[0-9]+$")
    private val NON_NEGATIVE_INT_REGEX = Regex("^[0-9]+$")
    private val VALID_COROUTINE_KEYS = CoroutineFindingKind.entries.map { it.key }.toSet()

    fun parseIntBaseline(
        text: String,
        sourceName: String = "<baseline>",
        kind: BaselineKind? = null,
    ): ParsedBaseline {
        val normalizedText = if (text.startsWith("\uFEFF")) text.substring(1) else text
        val rawLines = normalizedText.reader().readLines()
        val parsedLines = mutableListOf<BaselineLine>()
        val entries = linkedMapOf<String, Int>()
        val firstSeenLine = linkedMapOf<String, Int>()
        val formatErrors = mutableListOf<BaselineFormatError>()

        rawLines.forEachIndexed { idx, rawLine ->
            val lineNumber = idx + 1
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                parsedLines += BaselineLine.Trivia(lineNumber, rawLine)
                return@forEachIndexed
            }

            fun recordError(reason: String) {
                parsedLines += BaselineLine.Invalid(lineNumber, rawLine, reason)
                formatErrors += BaselineFormatError(
                    sourceName = sourceName,
                    lineNumber = lineNumber,
                    rawLine = rawLine,
                    reason = reason,
                )
            }

            if (rawLine.any { it.isISOControl() && it != '\t' }) {
                recordError("Line contains illegal control characters")
                return@forEachIndexed
            }

            val firstEq = trimmed.indexOf('=')
            val lastEq = trimmed.lastIndexOf('=')
            if (firstEq < 0) {
                recordError("Malformed baseline line (missing '=' separator)")
                return@forEachIndexed
            }
            if (firstEq != lastEq) {
                recordError("Malformed baseline line (multiple '=' separators)")
                return@forEachIndexed
            }

            val key = trimmed.substring(0, firstEq).trim()
            val valueText = trimmed.substring(firstEq + 1).trim()
            if (key.isEmpty()) {
                recordError("Empty key before '='")
                return@forEachIndexed
            }
            if (valueText.isEmpty()) {
                recordError("Empty value after '='")
                return@forEachIndexed
            }

            val keyError = validateKey(key, kind)
            if (keyError != null) {
                recordError(keyError)
                return@forEachIndexed
            }

            if (NEGATIVE_INT_REGEX.matches(valueText)) {
                recordError("Negative integer '$valueText' is not allowed")
                return@forEachIndexed
            }
            if (!NON_NEGATIVE_INT_REGEX.matches(valueText)) {
                recordError("Non-integer value '$valueText' (expected non-negative base-10 integer)")
                return@forEachIndexed
            }
            val value = valueText.toIntOrNull()
            if (value == null) {
                recordError("Integer value out of range: '$valueText'")
                return@forEachIndexed
            }

            val previousLine = firstSeenLine[key]
            if (previousLine != null) {
                recordError("Duplicate baseline key '$key' (first defined at line $previousLine)")
                return@forEachIndexed
            }

            firstSeenLine[key] = lineNumber
            entries[key] = value
            parsedLines += BaselineLine.Entry(
                lineNumber = lineNumber,
                rawText = rawLine,
                key = key,
                value = value,
            )
        }

        return ParsedBaseline(
            sourceName = sourceName,
            lines = parsedLines,
            entries = entries,
            formatErrors = formatErrors,
        )
    }

    private fun validateKey(key: String, kind: BaselineKind?): String? {
        if (key.any { it.isWhitespace() }) {
            return "Key '$key' contains illegal whitespace"
        }
        if ('\\' in key) {
            return "Key '$key' must use forward slashes '/'"
        }
        if (key.startsWith("/")) {
            return "Key '$key' must be repo-relative (no leading '/')"
        }

        val pathPart = when (kind) {
            BaselineKind.COMPOSABLE_PARAM_COUNT, BaselineKind.GHOST_DOC_REFS -> key.substringBefore("::")
            BaselineKind.COROUTINE_CANCELLATION -> key.substringBefore("|")
            else -> key.substringBefore("::").substringBefore("|")
        }
        if (pathPart.isEmpty() || pathPart.split('/').any { it.isEmpty() || it == "." || it == ".." }) {
            return "Key '$key' contains invalid path segments"
        }

        if (kind == null) {
            if ("::" in key && '#' in key.substringAfter("::")) {
                val suffixErr = validateComposableFuncSpec(key, key.substringAfter("::"))
                if (suffixErr != null) return suffixErr
            }
            return null
        }

        return when (kind) {
            BaselineKind.FILE_LINE_COUNT, BaselineKind.DEAD_CODE_SUPPRESS -> {
                when {
                    "::" in key || '|' in key || '#' in key ->
                        "Key '$key' contains unexpected delimiter for ${kind.fileName}"
                    !key.endsWith(".kt") ->
                        "Key '$key' must reference a .kt file"
                    else -> null
                }
            }
            BaselineKind.COMPOSABLE_PARAM_COUNT -> {
                val firstSep = key.indexOf("::")
                if (firstSep <= 0 || firstSep != key.lastIndexOf("::")) {
                    return "Composable baseline key '$key' must follow <path.kt>::<functionName>[#N]"
                }
                val path = key.substring(0, firstSep)
                if (!path.endsWith(".kt")) {
                    return "Composable baseline key '$key' path must end with .kt"
                }
                validateComposableFuncSpec(key, key.substring(firstSep + 2))
            }
            BaselineKind.COROUTINE_CANCELLATION -> {
                val pipeIdx = key.indexOf('|')
                if (pipeIdx <= 0 || pipeIdx != key.lastIndexOf('|')) {
                    return "Coroutine baseline key '$key' must follow <path.kt>|<runCatching|broadCatch>"
                }
                val path = key.substring(0, pipeIdx)
                val findingKey = key.substring(pipeIdx + 1)
                when {
                    !path.endsWith(".kt") -> "Coroutine baseline key '$key' path must end with .kt"
                    findingKey !in VALID_COROUTINE_KEYS ->
                        "Coroutine baseline key '$key' has unknown finding kind '$findingKey'"
                    else -> null
                }
            }
            BaselineKind.GHOST_DOC_REFS -> {
                val sep = key.indexOf("::")
                if (sep <= 0 || sep != key.lastIndexOf("::")) {
                    return "Ghost-doc baseline key '$key' must follow <path.kt>::<doc-ref.md>"
                }
                val path = key.substring(0, sep)
                val docRef = key.substring(sep + 2)
                when {
                    !path.endsWith(".kt") -> "Ghost-doc baseline key '$key' path must end with .kt"
                    docRef.isEmpty() || !docRef.endsWith(".md", ignoreCase = true) ->
                        "Ghost-doc baseline key '$key' must reference a .md target"
                    else -> null
                }
            }
        }
    }

    private fun validateComposableFuncSpec(fullKey: String, funcSpec: String): String? {
        if (funcSpec.isEmpty()) {
            return "Composable baseline key '$fullKey' has empty function name"
        }
        val firstHash = funcSpec.indexOf('#')
        val lastHash = funcSpec.lastIndexOf('#')
        if (firstHash != lastHash) {
            return "Composable baseline key '$fullKey' has multiple '#' overload markers"
        }
        val funcName = if (firstHash < 0) funcSpec else funcSpec.substring(0, firstHash)
        if (!isValidKotlinIdentifier(funcName)) {
            return "Composable baseline key '$fullKey' has invalid function identifier '$funcName'"
        }
        if (firstHash >= 0) {
            val indexText = funcSpec.substring(firstHash + 1)
            val ordinal = if (NON_NEGATIVE_INT_REGEX.matches(indexText)) indexText.toIntOrNull() else null
            if (ordinal == null || ordinal < 2) {
                return "Composable baseline key '$fullKey' has invalid overload suffix '#$indexText' (must be integer >= 2)"
            }
        }
        return null
    }

    private fun isValidKotlinIdentifier(name: String): Boolean {
        if (name.isEmpty()) return false
        val first = name[0]
        if (!(first.isLetter() || first == '_')) return false
        return name.all { it.isLetterOrDigit() || it == '_' }
    }
}
