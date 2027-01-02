package com.amplayer.navidrome.hygiene

import java.io.File

/**
 * Threshold bucket classification for dual-track file-size measurement.
 */
internal enum class LocBucket(val label: String) {
    UNRESTRICTED("unrestricted"),
    RESTRICTED("restricted"),
}

/**
 * Deterministic lexical effective-LOC measurement for a single Kotlin source string.
 *
 * Conservation invariant (holds for every input):
 * `(effectiveUnits - extraSemicolonStatements) + excludedPackageImportLines +
 *  excludedBlankOrCommentLines + excludedStructuralOnlyLines == physicalLines`.
 */
internal data class EffectiveLocCount(
    val physicalLines: Int,
    val effectiveUnits: Int,
    val semicolonPackedLines: Int,
    val extraSemicolonStatements: Int,
    val excludedPackageImportLines: Int,
    val excludedBlankOrCommentLines: Int,
    val excludedStructuralOnlyLines: Int,
) {
    val countedCodeLines: Int
        get() = effectiveUnits - extraSemicolonStatements
}

/**
 * Dual-track per-file measurement record comparing the current physical-line gate
 * against a candidate effective-statement-unit threshold.
 */
internal data class EffectiveLocFileRecord(
    val relativePath: String,
    val module: String,
    val physicalLines: Int,
    val effectiveUnits: Int,
    val semicolonPackedLines: Int,
    val extraSemicolonStatements: Int,
    val currentBucket: LocBucket,
    val candidateBucket: LocBucket,
    val deltaReason: String,
)

/**
 * Evaluation of a single candidate effective-unit threshold [candidateThreshold]
 * against the current physical-line threshold [currentPhysicalThreshold].
 */
internal data class ThresholdEvaluation(
    val candidateThreshold: Int,
    val currentPhysicalThreshold: Int,
    val records: List<EffectiveLocFileRecord>,
    val newlyRestricted: List<EffectiveLocFileRecord>,
    val exitingRestricted: List<EffectiveLocFileRecord>,
    val stillRestricted: List<EffectiveLocFileRecord>,
    val stillUnrestrictedCount: Int,
    val boundaryCrossingFiles: List<EffectiveLocFileRecord>,
)

/**
 * Before/after semicolon-expansion analysis for files sitting in the near-threshold
 * physical-line band (475..499 physical lines) that contain semicolon-packed statements.
 */
internal data class SemicolonBandExpansionRecord(
    val relativePath: String,
    val module: String,
    val physicalLinesBefore: Int,
    val expandedPhysicalLinesAfter: Int,
    val effectiveUnitsBefore: Int,
    val effectiveUnitsAfter: Int,
    val semicolonPackedLines: Int,
    val extraSemicolonStatements: Int,
    val crossesCurrentPhysicalThresholdAfterExpansion: Boolean,
    val caughtAtCandidateThresholds: List<Int>,
)

/**
 * Read-only dual-track measurement report across all production Kotlin files.
 */
internal data class EffectiveLocDualTrackReport(
    val scannedFileCount: Int,
    val currentPhysicalThreshold: Int,
    val currentRestrictedCount: Int,
    val baselineEntryCount: Int,
    val totalPhysicalLines: Int,
    val totalEffectiveUnits: Int,
    val totalSemicolonPackedLines: Int,
    val totalExtraSemicolonStatements: Int,
    val candidateEvaluations: List<ThresholdEvaluation>,
    val semicolonBandFiles: List<SemicolonBandExpansionRecord>,
)

/**
 * Pure lexical Effective Statement-Line counter for Kotlin production sources.
 *
 * ## Exact Deterministic Counting Rules
 *
 * 1. **Line Normalization & Physical Line Count**:
 *    - An optional leading UTF-8 BOM (`\uFEFF`) is ignored.
 *    - `\r\n` and standalone `\r` are normalized to `\n`.
 *    - Physical line count matches `BufferedReader.readLines().size` (and `HygieneMetricCollector`):
 *      an empty file has `0` physical lines; a single trailing newline does not add an extra blank line.
 *
 * 2. **Lexical Stripping (Single-Pass Stack Lexer)**:
 *    - Line comments (`// ...`) and block/KDoc comments (`/* ... */`, `/** ... */`, including arbitrarily
 *      nested `/* /* */ */`) emit no tokens while preserving exact line indices.
 *    - Char literals (`';'`, `'\''`, `'\\'`) emit a non-structural `LITERAL` token; semicolons inside
 *      char literals are never treated as statement separators.
 *    - Regular string literals (`"..."`) handle backslash escapes (`\"`, `\\`, `\$`) and emit a `LITERAL`
 *      token; semicolons in literal text are ignored.
 *    - Triple-quoted raw strings (`"""..."""`) span multiple lines, support greedy trailing quote runs
 *      (`""""`), and emit a `LITERAL` token on the opening line and on each non-blank interior line
 *      (blank interior lines and standalone closing `"""` lines emit no `LITERAL`). Embedded semicolons
 *      inside raw-string text (e.g., shaders or SQL) are never treated as statement separators.
 *    - String template expressions (`${ ... }`) inside both regular and raw strings push a Kotlin code
 *      state with balanced brace tracking, supporting nested strings, comments, blocks, and template
 *      expressions. Semicolons directly inside `${ ... }` (e.g., `"${a; b}"` or `"${run { a(); b() }}"`)
 *      are real Kotlin code tokens, whereas semicolons inside nested string literals (`"${foo("a; b")}"`)
 *      or escaped templates (`"\${a; b}"`) remain string text.
 *    - Backtick-escaped identifiers (`` `a;b` ``) are lexed as a single identifier token so embedded
 *      semicolons never split statements.
 *
 * 3. **Excluded Lines (0 Effective Units)**:
 *    - **Blank lines** and **comment-only lines** (zero tokens after lexical stripping).
 *    - **`package ...` and `import ...` headers** at top-level depth (brace/paren/bracket depth `0`),
 *      including wildcard imports (`import foo.*`), aliased imports (`import foo.A as B`), trailing
 *      semicolons, and multiline continuations (`package\n ...`, `import a.\n B`, `import a\n .B`,
 *      `import a.B\n as C`, `import a.B as\n C`). File annotations (e.g. `@file:Suppress(...)`) are
 *      normal code and remain counted.
 *    - **Structural closing/delimiter-only lines**: lines whose remaining tokens consist solely of
 *      brackets, braces, parentheses, commas, and semicolons (`{`, `}`, `(`, `)`, `[`, `]`, `,`, `;`).
 *      Adding blank lines, comments, standalone enum `;`, or standard parameter/block closing lines
 *      such as `)`, `}`, `),`, `})`, `) {` never increases effective units.
 *
 * 4. **Semicolon Packing Elimination**:
 *    - Each remaining code line is split on real `SEMICOLON` tokens.
 *    - A segment counts as a real statement only if it is not an excluded `package`/`import` header
 *      and contains at least one non-structural code token (identifier, keyword, literal, operator, etc.).
 *    - Standalone enum `;`, trailing enum entry `;` (e.g., `VALUE;`), single-line `enum class E { A; }`,
 *      redundant trailing `;` (`val x = 1;`, `if (ok) { run(); }`), and repeated empty `;;` contribute
 *      `0` extra semicolon statements.
 *    - If a line contains `N >= 1` real statements, it contributes `N` effective units; when `N > 1`,
 *      it increments `semicolonPackedLines` by `1` and `extraSemicolonStatements` by `N - 1`.
 *    - Expanding semicolon-packed statements onto separate lines preserves `effectiveUnits` identically.
 */
internal object EffectiveLocMetric {

    const val CURRENT_PHYSICAL_THRESHOLD: Int = 500
    const val SEMICOLON_BAND_MIN: Int = 475
    const val SEMICOLON_BAND_MAX: Int = 499
    val CANDIDATE_THRESHOLDS: List<Int> = listOf(400, 420, 440, 450, 480, 500)

    private enum class TokenKind {
        WORD,
        LITERAL,
        SEMICOLON,
        STRUCTURAL,
        DOT,
        STAR,
        OTHER,
    }

    private data class LexToken(
        val kind: TokenKind,
        val text: String,
        val offset: Int,
    )

    private sealed interface LexState {
        data object Code : LexState
        data object RegularString : LexState
        data object RawString : LexState
        data class TemplateExpr(var braceDepth: Int) : LexState
    }

    private enum class HeaderState {
        NONE,
        EXPECT_PACKAGE,
        MAYBE_PACKAGE,
        EXPECT_IMPORT,
        MAYBE_IMPORT,
    }

    private data class AnalysisResult(
        val normalizedBody: String,
        val hasTrailingNewline: Boolean,
        val count: EffectiveLocCount,
        val statementSeparatorOffsets: List<Int>,
    )

    fun measure(source: String): EffectiveLocCount = analyze(source).count

    /**
     * Expands every real multi-statement semicolon separator onto a new line while leaving
     * strings, comments, redundant trailing semicolons, and enum delimiters untouched.
     *
     * Satisfies `measure(expandSemicolonPackedStatements(src)).effectiveUnits == measure(src).effectiveUnits`.
     */
    fun expandSemicolonPackedStatements(source: String): String {
        val analysis = analyze(source)
        if (analysis.statementSeparatorOffsets.isEmpty()) {
            return if (analysis.hasTrailingNewline) {
                analysis.normalizedBody + "\n"
            } else {
                analysis.normalizedBody
            }
        }

        val body = analysis.normalizedBody
        val offsets = analysis.statementSeparatorOffsets
        val sb = StringBuilder(body.length + offsets.size)
        var cursor = 0
        for (semiOffset in offsets) {
            sb.append(body, cursor, semiOffset)
            sb.append('\n')
            cursor = semiOffset + 1
            while (cursor < body.length && (body[cursor] == ' ' || body[cursor] == '\t')) {
                cursor++
            }
        }
        if (cursor < body.length) {
            sb.append(body, cursor, body.length)
        }
        if (analysis.hasTrailingNewline) {
            sb.append('\n')
        }
        return sb.toString()
    }

    fun moduleForRelativePath(relativePath: String): String {
        val parts = relativePath.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return ":unknown"
        return when {
            parts[0] == "app" -> ":app"
            parts[0] == "core" && parts.size >= 2 -> ":core:${parts[1]}"
            else -> ":${parts[0]}"
        }
    }

    fun buildFileRecord(
        relativePath: String,
        count: EffectiveLocCount,
        candidateThreshold: Int,
        currentPhysicalThreshold: Int = CURRENT_PHYSICAL_THRESHOLD,
    ): EffectiveLocFileRecord {
        val currentBucket = if (count.physicalLines > currentPhysicalThreshold) {
            LocBucket.RESTRICTED
        } else {
            LocBucket.UNRESTRICTED
        }
        val candidateBucket = if (count.effectiveUnits > candidateThreshold) {
            LocBucket.RESTRICTED
        } else {
            LocBucket.UNRESTRICTED
        }
        val excludedLines = count.excludedPackageImportLines +
            count.excludedBlankOrCommentLines +
            count.excludedStructuralOnlyLines
        val deltaReason = classifyDeltaReason(
            currentBucket = currentBucket,
            candidateBucket = candidateBucket,
            candidateThreshold = candidateThreshold,
            count = count,
            excludedLines = excludedLines,
        )
        return EffectiveLocFileRecord(
            relativePath = relativePath,
            module = moduleForRelativePath(relativePath),
            physicalLines = count.physicalLines,
            effectiveUnits = count.effectiveUnits,
            semicolonPackedLines = count.semicolonPackedLines,
            extraSemicolonStatements = count.extraSemicolonStatements,
            currentBucket = currentBucket,
            candidateBucket = candidateBucket,
            deltaReason = deltaReason,
        )
    }

    private fun classifyDeltaReason(
        currentBucket: LocBucket,
        candidateBucket: LocBucket,
        candidateThreshold: Int,
        count: EffectiveLocCount,
        excludedLines: Int,
    ): String {
        val extra = count.extraSemicolonStatements
        val packed = count.semicolonPackedLines
        return when {
            currentBucket == LocBucket.UNRESTRICTED && candidateBucket == LocBucket.RESTRICTED -> {
                val unitsWithoutExtraSemis = count.countedCodeLines
                when {
                    extra > 0 && unitsWithoutExtraSemis <= candidateThreshold ->
                        "newly_restricted:semicolon_packing_exposed(extra=+$extra,packedLines=$packed)"
                    extra > 0 ->
                        "newly_restricted:threshold_tighter_and_semicolon_packing(extra=+$extra,excluded=-$excludedLines)"
                    else ->
                        "newly_restricted:dense_code_above_candidate_threshold(excluded=-$excludedLines)"
                }
            }
            currentBucket == LocBucket.RESTRICTED && candidateBucket == LocBucket.UNRESTRICTED ->
                "exiting_restricted:non_code_lines_excluded(excluded=-$excludedLines,extra=+$extra)"
            currentBucket == LocBucket.RESTRICTED && candidateBucket == LocBucket.RESTRICTED -> {
                if (extra > 0) {
                    "still_restricted:with_semicolon_packing(extra=+$extra,excluded=-$excludedLines)"
                } else {
                    "still_restricted:above_both_thresholds(excluded=-$excludedLines)"
                }
            }
            else -> {
                if (extra > 0) {
                    "within_both:has_semicolon_packing(extra=+$extra,excluded=-$excludedLines)"
                } else {
                    "within_both(excluded=-$excludedLines)"
                }
            }
        }
    }

    private fun analyze(rawSource: String): AnalysisResult {
        val normalized = normalizeSource(rawSource)
        if (normalized.isEmpty()) {
            return AnalysisResult(
                normalizedBody = "",
                hasTrailingNewline = false,
                count = EffectiveLocCount(
                    physicalLines = 0,
                    effectiveUnits = 0,
                    semicolonPackedLines = 0,
                    extraSemicolonStatements = 0,
                    excludedPackageImportLines = 0,
                    excludedBlankOrCommentLines = 0,
                    excludedStructuralOnlyLines = 0,
                ),
                statementSeparatorOffsets = emptyList(),
            )
        }

        val hasTrailingNewline = normalized.endsWith('\n')
        val body = if (hasTrailingNewline) normalized.substring(0, normalized.length - 1) else normalized
        val physicalLines = 1 + body.count { it == '\n' }
        val lexedLines = lexLines(body, physicalLines)

        var effectiveUnits = 0
        var semicolonPackedLines = 0
        var extraSemicolonStatements = 0
        var excludedPackageImportLines = 0
        var excludedBlankOrCommentLines = 0
        var excludedStructuralOnlyLines = 0
        val statementSeparatorOffsets = mutableListOf<Int>()

        var braceDepth = 0
        var parenDepth = 0
        var bracketDepth = 0
        var headerState = HeaderState.NONE

        for (lineTokens in lexedLines) {
            if (lineTokens.isEmpty()) {
                excludedBlankOrCommentLines++
                continue
            }

            val segments = splitLineSegments(lineTokens)
            var meaningfulCount = 0
            var hadHeaderSegment = false
            var pendingSeparatorOffset: Int? = null

            for (seg in segments) {
                val atTopLevel = braceDepth == 0 && parenDepth == 0 && bracketDepth == 0
                val segTokens = seg.tokens

                if (segTokens.isEmpty()) {
                    if (seg.trailingSemicolonOffset != null) {
                        headerState = HeaderState.NONE
                    }
                    continue
                }

                val isHeader = if (atTopLevel) {
                    val transition = classifyHeaderSegment(segTokens, headerState)
                    headerState = if (seg.trailingSemicolonOffset != null) {
                        HeaderState.NONE
                    } else {
                        transition.nextState
                    }
                    transition.isHeader
                } else {
                    headerState = HeaderState.NONE
                    false
                }

                for (tok in segTokens) {
                    if (tok.kind == TokenKind.STRUCTURAL) {
                        when (tok.text) {
                            "{" -> braceDepth++
                            "}" -> braceDepth = (braceDepth - 1).coerceAtLeast(0)
                            "(" -> parenDepth++
                            ")" -> parenDepth = (parenDepth - 1).coerceAtLeast(0)
                            "[" -> bracketDepth++
                            "]" -> bracketDepth = (bracketDepth - 1).coerceAtLeast(0)
                        }
                    }
                }

                if (isHeader) {
                    hadHeaderSegment = true
                    continue
                }

                if (isMeaningfulCodeSegment(segTokens)) {
                    if (meaningfulCount > 0 && pendingSeparatorOffset != null) {
                        statementSeparatorOffsets += pendingSeparatorOffset
                    }
                    meaningfulCount++
                    pendingSeparatorOffset = seg.trailingSemicolonOffset
                } else if (meaningfulCount > 0 && pendingSeparatorOffset == null) {
                    pendingSeparatorOffset = seg.trailingSemicolonOffset
                }
            }

            when {
                meaningfulCount == 0 && hadHeaderSegment -> excludedPackageImportLines++
                meaningfulCount == 0 -> excludedStructuralOnlyLines++
                else -> {
                    effectiveUnits += meaningfulCount
                    if (meaningfulCount > 1) {
                        semicolonPackedLines++
                        extraSemicolonStatements += meaningfulCount - 1
                    }
                }
            }
        }

        return AnalysisResult(
            normalizedBody = body,
            hasTrailingNewline = hasTrailingNewline,
            count = EffectiveLocCount(
                physicalLines = physicalLines,
                effectiveUnits = effectiveUnits,
                semicolonPackedLines = semicolonPackedLines,
                extraSemicolonStatements = extraSemicolonStatements,
                excludedPackageImportLines = excludedPackageImportLines,
                excludedBlankOrCommentLines = excludedBlankOrCommentLines,
                excludedStructuralOnlyLines = excludedStructuralOnlyLines,
            ),
            statementSeparatorOffsets = statementSeparatorOffsets,
        )
    }

    private data class LineSegment(
        val tokens: List<LexToken>,
        val trailingSemicolonOffset: Int?,
    )

    private fun splitLineSegments(lineTokens: List<LexToken>): List<LineSegment> {
        val result = mutableListOf<LineSegment>()
        var current = mutableListOf<LexToken>()
        for (tok in lineTokens) {
            if (tok.kind == TokenKind.SEMICOLON) {
                result += LineSegment(tokens = current, trailingSemicolonOffset = tok.offset)
                current = mutableListOf()
            } else {
                current += tok
            }
        }
        if (current.isNotEmpty()) {
            result += LineSegment(tokens = current, trailingSemicolonOffset = null)
        }
        return result
    }

    private fun isMeaningfulCodeSegment(tokens: List<LexToken>): Boolean =
        tokens.any { it.kind != TokenKind.STRUCTURAL && it.kind != TokenKind.SEMICOLON }

    private data class HeaderTransition(
        val isHeader: Boolean,
        val nextState: HeaderState,
    )

    private fun classifyHeaderSegment(
        tokens: List<LexToken>,
        currentState: HeaderState,
    ): HeaderTransition {
        val first = tokens.first()

        when (currentState) {
            HeaderState.EXPECT_PACKAGE -> {
                if (isPackageTokens(tokens)) {
                    val last = tokens.last()
                    val next = if (last.kind == TokenKind.DOT) {
                        HeaderState.EXPECT_PACKAGE
                    } else {
                        HeaderState.MAYBE_PACKAGE
                    }
                    return HeaderTransition(isHeader = true, nextState = next)
                }
            }
            HeaderState.MAYBE_PACKAGE -> {
                if (first.kind == TokenKind.DOT && isPackageTokens(tokens)) {
                    val last = tokens.last()
                    val next = if (last.kind == TokenKind.DOT) {
                        HeaderState.EXPECT_PACKAGE
                    } else {
                        HeaderState.MAYBE_PACKAGE
                    }
                    return HeaderTransition(isHeader = true, nextState = next)
                }
            }
            HeaderState.EXPECT_IMPORT -> {
                if (isImportTokens(tokens)) {
                    return HeaderTransition(isHeader = true, nextState = nextImportStateAfter(tokens))
                }
            }
            HeaderState.MAYBE_IMPORT -> {
                val continues = first.kind == TokenKind.DOT ||
                    (first.kind == TokenKind.WORD && first.text == "as")
                if (continues && isImportTokens(tokens)) {
                    return HeaderTransition(isHeader = true, nextState = nextImportStateAfter(tokens))
                }
            }
            HeaderState.NONE -> Unit
        }

        if (first.kind == TokenKind.WORD && first.text == "package") {
            val rest = tokens.drop(1)
            if (rest.isEmpty()) {
                return HeaderTransition(isHeader = true, nextState = HeaderState.EXPECT_PACKAGE)
            }
            if (rest.first().kind == TokenKind.WORD && isPackageTokens(rest)) {
                val last = rest.last()
                val next = if (last.kind == TokenKind.DOT) {
                    HeaderState.EXPECT_PACKAGE
                } else {
                    HeaderState.MAYBE_PACKAGE
                }
                return HeaderTransition(isHeader = true, nextState = next)
            }
        }

        if (first.kind == TokenKind.WORD && first.text == "import") {
            val rest = tokens.drop(1)
            if (rest.isEmpty()) {
                return HeaderTransition(isHeader = true, nextState = HeaderState.EXPECT_IMPORT)
            }
            if (rest.first().kind == TokenKind.WORD && isImportTokens(rest)) {
                return HeaderTransition(isHeader = true, nextState = nextImportStateAfter(rest))
            }
        }

        return HeaderTransition(isHeader = false, nextState = HeaderState.NONE)
    }

    private fun isPackageTokens(tokens: List<LexToken>): Boolean =
        tokens.all { it.kind == TokenKind.WORD || it.kind == TokenKind.DOT }

    private fun isImportTokens(tokens: List<LexToken>): Boolean =
        tokens.all { it.kind == TokenKind.WORD || it.kind == TokenKind.DOT || it.kind == TokenKind.STAR }

    private fun nextImportStateAfter(tokens: List<LexToken>): HeaderState {
        val last = tokens.last()
        if (last.kind == TokenKind.STAR) return HeaderState.NONE
        if (last.kind == TokenKind.DOT) return HeaderState.EXPECT_IMPORT
        if (last.kind == TokenKind.WORD && last.text == "as") return HeaderState.EXPECT_IMPORT
        val hasCompletedAlias = tokens.any { it.kind == TokenKind.WORD && it.text == "as" }
        return if (hasCompletedAlias) HeaderState.NONE else HeaderState.MAYBE_IMPORT
    }

    private fun normalizeSource(rawSource: String): String {
        val withoutBom = if (rawSource.startsWith('\uFEFF')) rawSource.substring(1) else rawSource
        if ('\r' !in withoutBom) return withoutBom
        val sb = StringBuilder(withoutBom.length)
        var i = 0
        val n = withoutBom.length
        while (i < n) {
            val c = withoutBom[i]
            if (c == '\r') {
                sb.append('\n')
                i += if (i + 1 < n && withoutBom[i + 1] == '\n') 2 else 1
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun lexLines(text: String, lineCount: Int): List<List<LexToken>> {
        val lines = List(lineCount) { mutableListOf<LexToken>() }
        val stack = ArrayDeque<LexState>()
        stack.addLast(LexState.Code)

        val n = text.length
        var i = 0
        var lineIndex = 0

        fun emit(kind: TokenKind, tokenText: String, offset: Int) {
            if (lineIndex in lines.indices) {
                lines[lineIndex] += LexToken(kind = kind, text = tokenText, offset = offset)
            }
        }

        fun emitLiteralIfNeeded(offset: Int) {
            if (lineIndex !in lines.indices) return
            val line = lines[lineIndex]
            if (line.isEmpty() || line.last().kind != TokenKind.LITERAL) {
                line += LexToken(kind = TokenKind.LITERAL, text = "\"\"", offset = offset)
            }
        }

        while (i < n) {
            val c = text[i]
            when (val state = stack.last()) {
                LexState.Code, is LexState.TemplateExpr -> {
                    when {
                        c == '\n' -> {
                            lineIndex++
                            i++
                        }
                        c == ' ' || c == '\t' || c == '\u000C' -> i++
                        c == '/' && i + 1 < n && text[i + 1] == '/' -> {
                            i += 2
                            while (i < n && text[i] != '\n') i++
                        }
                        c == '/' && i + 1 < n && text[i + 1] == '*' -> {
                            var depth = 1
                            i += 2
                            while (i < n && depth > 0) {
                                when {
                                    text[i] == '/' && i + 1 < n && text[i + 1] == '*' -> {
                                        depth++
                                        i += 2
                                    }
                                    text[i] == '*' && i + 1 < n && text[i + 1] == '/' -> {
                                        depth--
                                        i += 2
                                    }
                                    text[i] == '\n' -> {
                                        lineIndex++
                                        i++
                                    }
                                    else -> i++
                                }
                            }
                        }
                        c == '"' && i + 2 < n && text[i + 1] == '"' && text[i + 2] == '"' -> {
                            emit(TokenKind.LITERAL, "\"\"\"", i)
                            stack.addLast(LexState.RawString)
                            i += 3
                        }
                        c == '"' -> {
                            emit(TokenKind.LITERAL, "\"", i)
                            stack.addLast(LexState.RegularString)
                            i++
                        }
                        c == '\'' -> {
                            emit(TokenKind.LITERAL, "'", i)
                            i++
                            while (i < n && text[i] != '\n') {
                                if (text[i] == '\\' && i + 1 < n && text[i + 1] != '\n') {
                                    i += 2
                                    continue
                                }
                                if (text[i] == '\'') {
                                    i++
                                    break
                                }
                                i++
                            }
                        }
                        c == '`' -> {
                            val start = i
                            i++
                            while (i < n && text[i] != '`' && text[i] != '\n') i++
                            if (i < n && text[i] == '`') i++
                            emit(TokenKind.WORD, text.substring(start, i), start)
                        }
                        c == '{' -> {
                            if (state is LexState.TemplateExpr) {
                                state.braceDepth++
                            }
                            emit(TokenKind.STRUCTURAL, "{", i)
                            i++
                        }
                        c == '}' -> {
                            if (state is LexState.TemplateExpr) {
                                state.braceDepth--
                                if (state.braceDepth == 0) {
                                    stack.removeLast()
                                }
                            }
                            emit(TokenKind.STRUCTURAL, "}", i)
                            i++
                        }
                        c == ';' -> {
                            emit(TokenKind.SEMICOLON, ";", i)
                            i++
                        }
                        c == '(' || c == ')' || c == '[' || c == ']' || c == ',' -> {
                            emit(TokenKind.STRUCTURAL, c.toString(), i)
                            i++
                        }
                        c == '.' -> {
                            emit(TokenKind.DOT, ".", i)
                            i++
                        }
                        c == '*' -> {
                            emit(TokenKind.STAR, "*", i)
                            i++
                        }
                        c.isLetter() || c == '_' -> {
                            val start = i
                            i++
                            while (i < n && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                            emit(TokenKind.WORD, text.substring(start, i), start)
                        }
                        else -> {
                            emit(TokenKind.OTHER, c.toString(), i)
                            i++
                        }
                    }
                }

                LexState.RegularString -> {
                    when {
                        c == '\n' -> {
                            // Defensive recovery for unterminated regular string literal.
                            stack.removeLast()
                            lineIndex++
                            i++
                        }
                        c == '\\' && i + 1 < n && text[i + 1] != '\n' -> {
                            emitLiteralIfNeeded(i)
                            i += 2
                        }
                        c == '"' -> {
                            stack.removeLast()
                            i++
                        }
                        c == '$' && i + 1 < n && text[i + 1] == '{' -> {
                            stack.addLast(LexState.TemplateExpr(braceDepth = 1))
                            emit(TokenKind.STRUCTURAL, "{", i)
                            i += 2
                        }
                        else -> {
                            if (!c.isWhitespace()) {
                                emitLiteralIfNeeded(i)
                            }
                            i++
                        }
                    }
                }

                LexState.RawString -> {
                    when {
                        c == '\n' -> {
                            lineIndex++
                            i++
                        }
                        c == '"' && i + 2 < n && text[i + 1] == '"' && text[i + 2] == '"' -> {
                            var hasExtraQuotes = false
                            while (i + 3 < n && text[i + 3] == '"') {
                                hasExtraQuotes = true
                                i++
                            }
                            if (hasExtraQuotes) {
                                emitLiteralIfNeeded(i)
                            }
                            emit(TokenKind.STRUCTURAL, "\"\"\"", i)
                            stack.removeLast()
                            i += 3
                        }
                        c == '$' && i + 1 < n && text[i + 1] == '{' -> {
                            stack.addLast(LexState.TemplateExpr(braceDepth = 1))
                            emit(TokenKind.STRUCTURAL, "{", i)
                            i += 2
                        }
                        else -> {
                            if (!c.isWhitespace()) {
                                emitLiteralIfNeeded(i)
                            }
                            i++
                        }
                    }
                }
            }
        }

        return lines
    }
}

/**
 * Read-only dual-track report generator comparing the existing physical-line threshold
 * against candidate effective-statement-unit thresholds `L = 400, 420, 440, 450, 480, 500`.
 *
 * Never mutates baseline files or repository sources.
 */
internal object EffectiveLocReportGenerator {

    fun generate(
        repoRoot: File,
        candidateThresholds: List<Int> = EffectiveLocMetric.CANDIDATE_THRESHOLDS,
        currentPhysicalThreshold: Int = EffectiveLocMetric.CURRENT_PHYSICAL_THRESHOLD,
        fileReader: (File) -> String = { it.readText() },
    ): EffectiveLocDualTrackReport {
        val ktFiles = KotlinHygieneScanner.productionKotlinFiles(repoRoot)
        val sources = linkedMapOf<String, String>()
        for (file in ktFiles) {
            val relPath = file.relativeTo(repoRoot).invariantSeparatorsPath
            sources[relPath] = fileReader(file)
        }
        val baselineFile = BaselineKind.FILE_LINE_COUNT.baselineFile(repoRoot)
        val baselineEntryCount = if (baselineFile.isFile) {
            HygieneBaselineParser.parseIntBaseline(
                text = fileReader(baselineFile),
                sourceName = baselineFile.name,
                kind = BaselineKind.FILE_LINE_COUNT,
            ).entries.size
        } else {
            0
        }
        return generateFromSources(
            sourcesByRelativePath = sources,
            baselineEntryCount = baselineEntryCount,
            candidateThresholds = candidateThresholds,
            currentPhysicalThreshold = currentPhysicalThreshold,
        )
    }

    fun generateFromSources(
        sourcesByRelativePath: Map<String, String>,
        baselineEntryCount: Int = 0,
        candidateThresholds: List<Int> = EffectiveLocMetric.CANDIDATE_THRESHOLDS,
        currentPhysicalThreshold: Int = EffectiveLocMetric.CURRENT_PHYSICAL_THRESHOLD,
    ): EffectiveLocDualTrackReport {
        val sortedPaths = sourcesByRelativePath.keys.sorted()
        val measuredByPath = linkedMapOf<String, EffectiveLocCount>()
        for (path in sortedPaths) {
            measuredByPath[path] = EffectiveLocMetric.measure(sourcesByRelativePath.getValue(path))
        }

        val normalizedThresholds = candidateThresholds.distinct().sorted()
        val evaluations = normalizedThresholds.map { threshold ->
            val records = sortedPaths.map { path ->
                EffectiveLocMetric.buildFileRecord(
                    relativePath = path,
                    count = measuredByPath.getValue(path),
                    candidateThreshold = threshold,
                    currentPhysicalThreshold = currentPhysicalThreshold,
                )
            }
            val newlyRestricted = records
                .filter { it.currentBucket == LocBucket.UNRESTRICTED && it.candidateBucket == LocBucket.RESTRICTED }
                .sortedWith(compareByDescending<EffectiveLocFileRecord> { it.effectiveUnits }.thenBy { it.relativePath })
            val exitingRestricted = records
                .filter { it.currentBucket == LocBucket.RESTRICTED && it.candidateBucket == LocBucket.UNRESTRICTED }
                .sortedWith(compareByDescending<EffectiveLocFileRecord> { it.physicalLines }.thenBy { it.relativePath })
            val stillRestricted = records
                .filter { it.currentBucket == LocBucket.RESTRICTED && it.candidateBucket == LocBucket.RESTRICTED }
                .sortedWith(compareByDescending<EffectiveLocFileRecord> { it.effectiveUnits }.thenBy { it.relativePath })
            val stillUnrestrictedCount = records.count {
                it.currentBucket == LocBucket.UNRESTRICTED && it.candidateBucket == LocBucket.UNRESTRICTED
            }
            val boundaryCrossing = (newlyRestricted + exitingRestricted)
                .sortedBy { it.relativePath }

            ThresholdEvaluation(
                candidateThreshold = threshold,
                currentPhysicalThreshold = currentPhysicalThreshold,
                records = records,
                newlyRestricted = newlyRestricted,
                exitingRestricted = exitingRestricted,
                stillRestricted = stillRestricted,
                stillUnrestrictedCount = stillUnrestrictedCount,
                boundaryCrossingFiles = boundaryCrossing,
            )
        }

        val semicolonBandFiles = sortedPaths.mapNotNull { path ->
            val before = measuredByPath.getValue(path)
            if (before.physicalLines !in EffectiveLocMetric.SEMICOLON_BAND_MIN..EffectiveLocMetric.SEMICOLON_BAND_MAX) {
                return@mapNotNull null
            }
            if (before.extraSemicolonStatements <= 0) {
                return@mapNotNull null
            }
            val expandedSource = EffectiveLocMetric.expandSemicolonPackedStatements(
                sourcesByRelativePath.getValue(path),
            )
            val after = EffectiveLocMetric.measure(expandedSource)
            SemicolonBandExpansionRecord(
                relativePath = path,
                module = EffectiveLocMetric.moduleForRelativePath(path),
                physicalLinesBefore = before.physicalLines,
                expandedPhysicalLinesAfter = after.physicalLines,
                effectiveUnitsBefore = before.effectiveUnits,
                effectiveUnitsAfter = after.effectiveUnits,
                semicolonPackedLines = before.semicolonPackedLines,
                extraSemicolonStatements = before.extraSemicolonStatements,
                crossesCurrentPhysicalThresholdAfterExpansion = after.physicalLines > currentPhysicalThreshold,
                caughtAtCandidateThresholds = normalizedThresholds.filter { before.effectiveUnits > it },
            )
        }.sortedWith(
            compareByDescending<SemicolonBandExpansionRecord> { it.extraSemicolonStatements }
                .thenByDescending { it.physicalLinesBefore }
                .thenBy { it.relativePath },
        )

        val allCounts = measuredByPath.values
        return EffectiveLocDualTrackReport(
            scannedFileCount = sortedPaths.size,
            currentPhysicalThreshold = currentPhysicalThreshold,
            currentRestrictedCount = allCounts.count { it.physicalLines > currentPhysicalThreshold },
            baselineEntryCount = baselineEntryCount,
            totalPhysicalLines = allCounts.sumOf { it.physicalLines },
            totalEffectiveUnits = allCounts.sumOf { it.effectiveUnits },
            totalSemicolonPackedLines = allCounts.sumOf { it.semicolonPackedLines },
            totalExtraSemicolonStatements = allCounts.sumOf { it.extraSemicolonStatements },
            candidateEvaluations = evaluations,
            semicolonBandFiles = semicolonBandFiles,
        )
    }

    fun renderConciseSummary(report: EffectiveLocDualTrackReport): String = buildString {
        appendLine("Effective LOC Dual-Track Summary (read-only)")
        appendLine(
            "  scannedFiles=${report.scannedFileCount}, " +
                "currentRestricted(>${report.currentPhysicalThreshold})=${report.currentRestrictedCount} " +
                "(baselineEntries=${report.baselineEntryCount}), " +
                "physicalLines=${report.totalPhysicalLines}, " +
                "effectiveUnits=${report.totalEffectiveUnits}, " +
                "semicolonPackedLines=${report.totalSemicolonPackedLines}, " +
                "extraSemicolonStatements=${report.totalExtraSemicolonStatements}",
        )
        for (eval in report.candidateEvaluations) {
            val totalCandidateRestricted = eval.stillRestricted.size + eval.newlyRestricted.size
            appendLine(
                "  L=${eval.candidateThreshold}: " +
                    "restricted=$totalCandidateRestricted " +
                    "(still=${eval.stillRestricted.size}, " +
                    "newly=+${eval.newlyRestricted.size}, " +
                    "exiting=-${eval.exitingRestricted.size}, " +
                    "boundaryCrossings=${eval.boundaryCrossingFiles.size})",
            )
        }
        val crossingAfterExpansion = report.semicolonBandFiles.count {
            it.crossesCurrentPhysicalThresholdAfterExpansion
        }
        appendLine(
            "  475-499 band semicolon-packed files: ${report.semicolonBandFiles.size} " +
                "(exceed >${report.currentPhysicalThreshold} physical lines after expansion: $crossingAfterExpansion)",
        )
    }.trimEnd()

    fun renderMarkdownReport(report: EffectiveLocDualTrackReport): String = buildString {
        appendLine("# Effective LOC Dual-Track Read-Only Report")
        appendLine()
        appendLine("## Overview")
        appendLine()
        appendLine("- Scanned production Kotlin files: **${report.scannedFileCount}**")
        appendLine("- Current physical-line gate (`>${report.currentPhysicalThreshold}`): **${report.currentRestrictedCount}** restricted files (baseline entries: **${report.baselineEntryCount}**)")
        appendLine("- Total physical lines: **${report.totalPhysicalLines}**")
        appendLine("- Total effective statement units: **${report.totalEffectiveUnits}**")
        appendLine("- Semicolon-packed lines: **${report.totalSemicolonPackedLines}** (`+${report.totalExtraSemicolonStatements}` extra statements)")
        appendLine()
        appendLine("## Candidate Threshold Matrix")
        appendLine()
        appendLine("| Candidate L | Candidate Restricted | Still Restricted | Newly Restricted | Exiting Restricted | Boundary Crossings | Still Unrestricted |")
        appendLine("| ---: | ---: | ---: | ---: | ---: | ---: | ---: |")
        for (eval in report.candidateEvaluations) {
            val totalRestricted = eval.stillRestricted.size + eval.newlyRestricted.size
            appendLine(
                "| ${eval.candidateThreshold} | $totalRestricted | ${eval.stillRestricted.size} | " +
                    "${eval.newlyRestricted.size} | ${eval.exitingRestricted.size} | " +
                    "${eval.boundaryCrossingFiles.size} | ${eval.stillUnrestrictedCount} |",
            )
        }
        appendLine()
        appendLine("## 475-499 Physical-Line Band: Semicolon-Packed Before/After Expansion")
        appendLine()
        if (report.semicolonBandFiles.isEmpty()) {
            appendLine("No semicolon-packed files found in the 475-499 physical-line band.")
        } else {
            appendLine("| File | Module | Physical Before | Physical After Expansion | Effective Before | Effective After | Packed Lines | Extra Stmts | Exceeds >${report.currentPhysicalThreshold} After | Caught At L |")
            appendLine("| :--- | :--- | ---: | ---: | ---: | ---: | ---: | ---: | :---: | :--- |")
            for (item in report.semicolonBandFiles) {
                val caught = if (item.caughtAtCandidateThresholds.isEmpty()) {
                    "none"
                } else {
                    item.caughtAtCandidateThresholds.joinToString(", ")
                }
                val exceedsLabel = if (item.crossesCurrentPhysicalThresholdAfterExpansion) "yes" else "no"
                appendLine(
                    "| `${item.relativePath}` | `${item.module}` | ${item.physicalLinesBefore} | " +
                        "${item.expandedPhysicalLinesAfter} | ${item.effectiveUnitsBefore} | ${item.effectiveUnitsAfter} | " +
                        "${item.semicolonPackedLines} | +${item.extraSemicolonStatements} | $exceedsLabel | $caught |",
                )
            }
        }
        appendLine()
        appendLine("## Boundary-Crossing Files By Candidate Threshold")
        for (eval in report.candidateEvaluations) {
            appendLine()
            appendLine("### L = ${eval.candidateThreshold} (newly=${eval.newlyRestricted.size}, exiting=${eval.exitingRestricted.size})")
            appendLine()
            if (eval.boundaryCrossingFiles.isEmpty()) {
                appendLine("No boundary-crossing files.")
                continue
            }
            appendLine("| File | Module | Physical | Effective | Packed Lines | Extra Stmts | Current | Candidate | Delta Reason |")
            appendLine("| :--- | :--- | ---: | ---: | ---: | ---: | :--- | :--- | :--- |")
            for (rec in eval.boundaryCrossingFiles) {
                appendLine(
                    "| `${rec.relativePath}` | `${rec.module}` | ${rec.physicalLines} | ${rec.effectiveUnits} | " +
                        "${rec.semicolonPackedLines} | +${rec.extraSemicolonStatements} | ${rec.currentBucket.label} | " +
                        "${rec.candidateBucket.label} | `${rec.deltaReason}` |",
                )
            }
        }
    }.trimEnd() + "\n"
}
