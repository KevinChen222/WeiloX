package com.amplayer.navidrome.hygiene

import java.io.File

internal data class CommentLine(
    val lineNumber: Int,
    val text: String,
)

internal data class ComposableParamInfo(
    val relativePath: String,
    val functionName: String,
    val lineNumber: Int,
    val paramCount: Int,
)

internal data class CoroutineCancellationFinding(
    val relativePath: String,
    val lineNumber: Int,
    val kind: CoroutineFindingKind,
    val snippet: String,
)

internal enum class CoroutineFindingKind(val key: String) {
    RUN_CATCHING("runCatching"),
    BROAD_CATCH("broadCatch"),
}

internal data class ExplicitCancellationCatchReviewItem(
    val relativePath: String,
    val lineNumber: Int,
    val catchHeader: String,
    val snippet: String,
)

internal data class SuppressFinding(
    val relativePath: String,
    val lineNumber: Int,
    val token: String,
)

/**
 * Zero-dependency Kotlin source scanner for JVM hygiene guard tests.
 * Preserves newline positions when stripping comments and string literals so every finding
 * reports its exact 1-based line number in the original file.
 */
internal object KotlinHygieneScanner {

    private val funModifiers = setOf(
        "public", "private", "internal", "protected",
        "override", "open", "final", "abstract",
        "inline", "noinline", "crossinline", "tailrec",
        "operator", "infix", "external", "expect", "actual", "suspend",
    )

    private val declStopWords = setOf(
        "fun", "val", "var", "package", "import", "typealias", "class", "interface", "object",
    )

    private val memberStartKeywords = setOf(
        "fun", "suspend", "override", "private", "internal", "public", "protected",
        "val", "var", "class", "interface", "object", "sealed", "data", "enum",
        "typealias", "companion",
    )

    private val coroutineBuilders = setOf(
        "launch", "async", "withContext", "coroutineScope", "supervisorScope",
        "runBlocking", "LaunchedEffect", "produceState", "awaitPointerEventScope",
        "flow", "channelFlow", "callbackFlow", "collect", "collectLatest",
        "mapLatest", "flatMapLatest", "transformLatest", "withTimeout",
        "withTimeoutOrNull", "withLock", "withTransaction", "repeatOnLifecycle",
    )

    private val funKeywordRegex = Regex("(?<![A-Za-z0-9_.])fun(?![A-Za-z0-9_])")
    private val objectKeywordRegex = Regex("(?<![A-Za-z0-9_.])object(?![A-Za-z0-9_])")
    private val builderRegex = Regex("\\b(${coroutineBuilders.joinToString("|")})\\b")
    private val bareRunCatchingRegex = Regex("(?<![A-Za-z0-9_])runCatching\\s*\\{")
    private val broadCatchRegex = Regex(
        "\\bcatch\\s*\\(\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*:\\s*(?:kotlin\\.|java\\.lang\\.)?(Exception|Throwable)\\b[^)]*\\)\\s*\\{",
    )
    private val exactCancellationTypeRegex = Regex(
        ":\\s*(?:kotlinx\\.coroutines\\.|java\\.util\\.concurrent\\.)?CancellationException\\b",
    )
    private val explicitCancellationCatchRegex = Regex(
        "\\bcatch\\s*\\(\\s*[A-Za-z_][A-Za-z0-9_]*\\s*:\\s*(?:kotlinx\\.coroutines\\.|java\\.util\\.concurrent\\.)?CancellationException\\b[^)]*\\)\\s*\\{",
    )
    private val conditionalControlKeywords = setOf("if", "while", "for", "when")
    private val packageRegex = Regex("^\\s*package\\s+([A-Za-z0-9_.]+)", RegexOption.MULTILINE)
    private val trailingNameRegex = Regex("([A-Za-z_][A-Za-z0-9_]*)\\s*$")

    fun resolveRepoRoot(): File {
        var current = File(System.getProperty("user.dir") ?: ".").canonicalFile
        repeat(6) {
            if (File(current, "settings.gradle.kts").isFile && File(current, "app/src/main").isDirectory) {
                return current
            }
            current = current.parentFile ?: return current
        }
        error("Unable to locate repository root from ${System.getProperty("user.dir")}")
    }

    fun productionKotlinFiles(repoRoot: File): List<File> {
        val roots = buildList {
            val appMain = File(repoRoot, "app/src/main")
            if (appMain.isDirectory) add(appMain)
            val coreDir = File(repoRoot, "core")
            if (coreDir.isDirectory) {
                coreDir.listFiles { f -> f.isDirectory }
                    ?.sortedBy { it.name }
                    ?.forEach { moduleDir ->
                        val mainDir = File(moduleDir, "src/main")
                        if (mainDir.isDirectory) add(mainDir)
                    }
            }
        }
        return roots.flatMap { root ->
            root.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .toList()
        }.sortedBy { it.relativeTo(repoRoot).invariantSeparatorsPath }
    }

    fun loadIntBaseline(file: File, kind: BaselineKind? = null): Map<String, Int> {
        require(file.isFile) { "Missing hygiene baseline file: ${file.absolutePath}" }
        val parsed = HygieneBaselineParser.parseIntBaseline(
            text = file.readText(),
            sourceName = file.name,
            kind = kind,
        )
        require(parsed.isValid) {
            "Invalid hygiene baseline ${file.name} (${parsed.formatErrors.size} error(s)):\n" +
                parsed.formatErrors.joinToString("\n") { err ->
                    "${err.sourceName}:${err.lineNumber} — ${err.reason}: '${err.rawLine}'"
                }
        }
        return parsed.entries
    }

    /**
     * Replaces comments (`//`, nested `/* */`), string literals (`"..."`, `"""..."""`),
     * and char literals (`'...'`) with spaces while keeping every `\n` intact.
     */
    fun stripCommentsAndStrings(source: String): String {
        val out = source.toCharArray()
        val n = source.length
        var i = 0
        while (i < n) {
            val c = source[i]
            when {
                c == '/' && i + 1 < n && source[i + 1] == '/' -> {
                    while (i < n && source[i] != '\n') {
                        out[i] = ' '
                        i++
                    }
                }
                c == '/' && i + 1 < n && source[i + 1] == '*' -> {
                    var depth = 1
                    out[i] = ' '
                    out[i + 1] = ' '
                    i += 2
                    while (i < n && depth > 0) {
                        if (source[i] == '/' && i + 1 < n && source[i + 1] == '*') {
                            depth++
                            out[i] = ' '
                            out[i + 1] = ' '
                            i += 2
                        } else if (source[i] == '*' && i + 1 < n && source[i + 1] == '/') {
                            depth--
                            out[i] = ' '
                            out[i + 1] = ' '
                            i += 2
                        } else {
                            if (source[i] != '\n') out[i] = ' '
                            i++
                        }
                    }
                }
                c == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"' -> {
                    out[i] = ' '
                    out[i + 1] = ' '
                    out[i + 2] = ' '
                    i += 3
                    while (i < n) {
                        if (source[i] == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"') {
                            while (i + 3 < n && source[i + 3] == '"') {
                                out[i] = ' '
                                i++
                            }
                            out[i] = ' '
                            out[i + 1] = ' '
                            out[i + 2] = ' '
                            i += 3
                            break
                        }
                        if (source[i] != '\n') out[i] = ' '
                        i++
                    }
                }
                c == '"' -> {
                    out[i] = ' '
                    i++
                    while (i < n && source[i] != '\n') {
                        if (source[i] == '\\' && i + 1 < n) {
                            out[i] = ' '
                            if (source[i + 1] != '\n') out[i + 1] = ' '
                            i += 2
                            continue
                        }
                        if (source[i] == '"') {
                            out[i] = ' '
                            i++
                            break
                        }
                        out[i] = ' '
                        i++
                    }
                }
                c == '\'' -> {
                    out[i] = ' '
                    i++
                    while (i < n && source[i] != '\n') {
                        if (source[i] == '\\' && i + 1 < n) {
                            out[i] = ' '
                            if (source[i + 1] != '\n') out[i + 1] = ' '
                            i += 2
                            continue
                        }
                        if (source[i] == '\'') {
                            out[i] = ' '
                            i++
                            break
                        }
                        out[i] = ' '
                        i++
                    }
                }
                else -> i++
            }
        }
        return String(out)
    }

    /**
     * Strips only comments (`//` and nested `/* */`), preserving string literals.
     * Useful for inspecting `@Suppress("...")` annotations without matching commented-out annotations.
     */
    fun stripCommentsOnly(source: String): String {
        val out = source.toCharArray()
        val n = source.length
        var i = 0
        while (i < n) {
            val c = source[i]
            when {
                c == '/' && i + 1 < n && source[i + 1] == '/' -> {
                    while (i < n && source[i] != '\n') {
                        out[i] = ' '
                        i++
                    }
                }
                c == '/' && i + 1 < n && source[i + 1] == '*' -> {
                    var depth = 1
                    out[i] = ' '
                    out[i + 1] = ' '
                    i += 2
                    while (i < n && depth > 0) {
                        if (source[i] == '/' && i + 1 < n && source[i + 1] == '*') {
                            depth++
                            out[i] = ' '
                            out[i + 1] = ' '
                            i += 2
                        } else if (source[i] == '*' && i + 1 < n && source[i + 1] == '/') {
                            depth--
                            out[i] = ' '
                            out[i + 1] = ' '
                            i += 2
                        } else {
                            if (source[i] != '\n') out[i] = ' '
                            i++
                        }
                    }
                }
                c == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"' -> {
                    i += 3
                    while (i < n) {
                        if (source[i] == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"') {
                            while (i + 3 < n && source[i + 3] == '"') i++
                            i += 3
                            break
                        }
                        i++
                    }
                }
                c == '"' -> {
                    i++
                    while (i < n && source[i] != '\n') {
                        if (source[i] == '\\' && i + 1 < n) {
                            i += 2
                            continue
                        }
                        if (source[i] == '"') {
                            i++
                            break
                        }
                        i++
                    }
                }
                c == '\'' -> {
                    i++
                    while (i < n && source[i] != '\n') {
                        if (source[i] == '\\' && i + 1 < n) {
                            i += 2
                            continue
                        }
                        if (source[i] == '\'') {
                            i++
                            break
                        }
                        i++
                    }
                }
                else -> i++
            }
        }
        return String(out)
    }

    /**
     * Extracts all comment text segments grouped by 1-based source line number.
     */
    fun extractCommentLines(source: String): List<CommentLine> {
        val comments = mutableListOf<CommentLine>()
        val n = source.length
        var i = 0
        var line = 1
        while (i < n) {
            val c = source[i]
            when {
                c == '\n' -> {
                    line++
                    i++
                }
                c == '/' && i + 1 < n && source[i + 1] == '/' -> {
                    val start = i
                    while (i < n && source[i] != '\n') i++
                    comments += CommentLine(line, source.substring(start, i))
                }
                c == '/' && i + 1 < n && source[i + 1] == '*' -> {
                    var depth = 1
                    val startLine = line
                    val buf = StringBuilder()
                    buf.append("/*")
                    i += 2
                    var curLine = startLine
                    while (i < n && depth > 0) {
                        if (source[i] == '\n') {
                            comments += CommentLine(curLine, buf.toString())
                            buf.setLength(0)
                            curLine++
                            line++
                            i++
                        } else if (source[i] == '/' && i + 1 < n && source[i + 1] == '*') {
                            depth++
                            buf.append("/*")
                            i += 2
                        } else if (source[i] == '*' && i + 1 < n && source[i + 1] == '/') {
                            depth--
                            buf.append("*/")
                            i += 2
                        } else {
                            buf.append(source[i])
                            i++
                        }
                    }
                    if (buf.isNotEmpty()) {
                        comments += CommentLine(curLine, buf.toString())
                    }
                }
                c == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"' -> {
                    i += 3
                    while (i < n) {
                        if (source[i] == '\n') {
                            line++
                            i++
                        } else if (source[i] == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"') {
                            while (i + 3 < n && source[i + 3] == '"') i++
                            i += 3
                            break
                        } else {
                            i++
                        }
                    }
                }
                c == '"' -> {
                    i++
                    while (i < n && source[i] != '\n') {
                        if (source[i] == '\\' && i + 1 < n) {
                            i += 2
                            continue
                        }
                        if (source[i] == '"') {
                            i++
                            break
                        }
                        i++
                    }
                }
                c == '\'' -> {
                    i++
                    while (i < n && source[i] != '\n') {
                        if (source[i] == '\\' && i + 1 < n) {
                            i += 2
                            continue
                        }
                        if (source[i] == '\'') {
                            i++
                            break
                        }
                        i++
                    }
                }
                else -> i++
            }
        }
        return comments
    }

    fun lineNumberAt(text: String, offset: Int): Int {
        var line = 1
        val limit = offset.coerceAtMost(text.length)
        for (i in 0 until limit) {
            if (text[i] == '\n') line++
        }
        return line
    }

    fun parseComposableFunctions(relativePath: String, stripped: String): List<ComposableParamInfo> {
        val results = mutableListOf<ComposableParamInfo>()
        val n = stripped.length
        for (match in funKeywordRegex.findAll(stripped)) {
            val funPos = match.range.first
            if (!hasComposableAnnotation(stripped, funPos)) continue
            var i = match.range.last + 1
            while (i < n && stripped[i].isWhitespace()) i++
            if (i < n && stripped[i] == '<') {
                var ad = 1
                i++
                while (i < n && ad > 0) {
                    if (stripped[i] == '<') ad++
                    else if (stripped[i] == '>' && (i == 0 || stripped[i - 1] != '-')) ad--
                    i++
                }
                while (i < n && stripped[i].isWhitespace()) i++
            }
            val nameStart = i
            var ad = 0
            while (i < n) {
                val ch = stripped[i]
                when {
                    ch == '<' -> ad++
                    ch == '>' && (i == 0 || stripped[i - 1] != '-') -> ad = (ad - 1).coerceAtLeast(0)
                    ad == 0 && ch == '(' -> break
                    ad == 0 && (ch == '{' || ch == '}' || ch == ';' || ch == '=') -> {
                        i = -1
                        break
                    }
                }
                i++
            }
            if (i < 0 || i >= n || stripped[i] != '(') continue
            val header = stripped.substring(nameStart, i).trim()
            val funcName = trailingNameRegex.find(header)?.groupValues?.get(1) ?: continue
            i++
            var pd = 1
            var angleDepth = 0
            var bracketDepth = 0
            var braceDepth = 0
            var paramCount = 0
            var hasTokenInSegment = false
            while (i < n && pd > 0) {
                val ch = stripped[i]
                when {
                    ch == '(' -> {
                        pd++
                        hasTokenInSegment = true
                    }
                    ch == ')' -> {
                        pd--
                        if (pd == 0) {
                            if (hasTokenInSegment) paramCount++
                            break
                        }
                        hasTokenInSegment = true
                    }
                    ch == '<' -> {
                        angleDepth++
                        hasTokenInSegment = true
                    }
                    ch == '>' && (i == 0 || stripped[i - 1] != '-') -> {
                        angleDepth = (angleDepth - 1).coerceAtLeast(0)
                        hasTokenInSegment = true
                    }
                    ch == '[' -> {
                        bracketDepth++
                        hasTokenInSegment = true
                    }
                    ch == ']' -> {
                        bracketDepth = (bracketDepth - 1).coerceAtLeast(0)
                        hasTokenInSegment = true
                    }
                    ch == '{' -> {
                        braceDepth++
                        hasTokenInSegment = true
                    }
                    ch == '}' -> {
                        braceDepth = (braceDepth - 1).coerceAtLeast(0)
                        hasTokenInSegment = true
                    }
                    ch == ',' && pd == 1 && angleDepth == 0 && bracketDepth == 0 && braceDepth == 0 -> {
                        if (hasTokenInSegment) paramCount++
                        hasTokenInSegment = false
                    }
                    !ch.isWhitespace() -> hasTokenInSegment = true
                }
                i++
            }
            results += ComposableParamInfo(
                relativePath = relativePath,
                functionName = funcName,
                lineNumber = lineNumberAt(stripped, funPos),
                paramCount = paramCount,
            )
        }
        return results
    }

    private fun hasComposableAnnotation(stripped: String, funPos: Int): Boolean {
        var idx = funPos - 1
        var foundComposable = false
        while (idx >= 0) {
            while (idx >= 0 && stripped[idx].isWhitespace()) idx--
            if (idx < 0) break
            if (stripped[idx] == ')') {
                var pd = 1
                idx--
                while (idx >= 0 && pd > 0) {
                    if (stripped[idx] == ')') pd++
                    else if (stripped[idx] == '(') pd--
                    idx--
                }
                if (pd != 0) break
                while (idx >= 0 && stripped[idx].isWhitespace()) idx--
                val endName = idx + 1
                while (idx >= 0 && (stripped[idx].isLetterOrDigit() || stripped[idx] in "_.:")) idx--
                if (idx >= 0 && stripped[idx] == '@') {
                    val ann = stripped.substring(idx + 1, endName)
                    if (ann == "Composable" || ann.endsWith(".Composable") || ann.endsWith(":Composable")) {
                        foundComposable = true
                    }
                    idx--
                    continue
                } else {
                    break
                }
            } else if (stripped[idx].isLetterOrDigit() || stripped[idx] == '_') {
                val endTok = idx + 1
                while (idx >= 0 && (stripped[idx].isLetterOrDigit() || stripped[idx] in "_.:")) idx--
                val tok = stripped.substring(idx + 1, endTok)
                if (idx >= 0 && stripped[idx] == '@') {
                    if (tok == "Composable" || tok.endsWith(".Composable") || tok.endsWith(":Composable")) {
                        foundComposable = true
                    }
                    idx--
                    continue
                } else if (tok in funModifiers) {
                    continue
                } else {
                    break
                }
            } else {
                break
            }
        }
        return foundComposable
    }

    fun scanCoroutineCancellationFindings(
        relativePath: String,
        rawSource: String,
        stripped: String,
    ): List<CoroutineCancellationFinding> {
        val spans = computeSuspendSpans(stripped)
        if (spans.none { it.isSuspend }) return emptyList()
        val lines = rawSource.lines()
        val findings = mutableListOf<CoroutineCancellationFinding>()

        for (match in bareRunCatchingRegex.findAll(stripped)) {
            val pos = match.range.first
            if (!isInSuspendScope(pos, spans)) continue
            val lineNo = lineNumberAt(stripped, pos)
            findings += CoroutineCancellationFinding(
                relativePath = relativePath,
                lineNumber = lineNo,
                kind = CoroutineFindingKind.RUN_CATCHING,
                snippet = lines.getOrNull(lineNo - 1)?.trim()?.take(100).orEmpty(),
            )
        }

        for (match in broadCatchRegex.findAll(stripped)) {
            val pos = match.range.first
            if (!isInSuspendScope(pos, spans)) continue
            val bracePos = stripped.indexOf('{', match.range.last)
            if (bracePos < 0) continue
            val endBrace = findMatching(stripped, bracePos, '{', '}')
            val body = stripped.substring(bracePos + 1, endBrace)
            val catchVar = match.groupValues[1]
            if (hasPrecedingCancellationCatch(stripped, pos)) continue
            if (rethrowsCaughtCancellation(body, catchVar)) continue
            if (hasUnconditionalTopLevelThrow(body)) continue
            val lineNo = lineNumberAt(stripped, pos)
            findings += CoroutineCancellationFinding(
                relativePath = relativePath,
                lineNumber = lineNo,
                kind = CoroutineFindingKind.BROAD_CATCH,
                snippet = lines.getOrNull(lineNo - 1)?.trim()?.take(100).orEmpty(),
            )
        }

        return findings
    }

    /**
     * Advisory scanner for explicit `catch (...: CancellationException)` blocks in suspend/builder
     * scopes that do not contain an unconditional top-level `throw`. Reported for manual review.
     */
    fun scanExplicitCancellationCatchesWithoutRethrow(
        relativePath: String,
        rawSource: String,
        stripped: String,
    ): List<ExplicitCancellationCatchReviewItem> {
        val spans = computeSuspendSpans(stripped)
        if (spans.none { it.isSuspend }) return emptyList()
        val lines = rawSource.lines()
        val items = mutableListOf<ExplicitCancellationCatchReviewItem>()

        for (match in explicitCancellationCatchRegex.findAll(stripped)) {
            val pos = match.range.first
            if (!isInSuspendScope(pos, spans)) continue
            val bracePos = stripped.indexOf('{', match.range.last)
            if (bracePos < 0) continue
            val endBrace = findMatching(stripped, bracePos, '{', '}')
            val body = stripped.substring(bracePos + 1, endBrace)
            if (hasUnconditionalTopLevelThrow(body)) continue
            val lineNo = lineNumberAt(stripped, pos)
            items += ExplicitCancellationCatchReviewItem(
                relativePath = relativePath,
                lineNumber = lineNo,
                catchHeader = match.value.trim().replace(Regex("\\s+"), " "),
                snippet = lines.getOrNull(lineNo - 1)?.trim()?.take(100).orEmpty(),
            )
        }

        return items
    }

    private data class ScopeSpan(
        val start: Int,
        val end: Int,
        val isSuspend: Boolean,
    )

    private fun computeSuspendSpans(stripped: String): List<ScopeSpan> {
        val n = stripped.length
        val spans = mutableListOf<ScopeSpan>()
        val funBodyStarts = hashSetOf<Int>()

        for (match in funKeywordRegex.findAll(stripped)) {
            val funPos = match.range.first
            val isSuspend = hasSuspendModifier(stripped, funPos)
            var i = match.range.last + 1
            var ad = 0
            while (i < n) {
                val ch = stripped[i]
                when {
                    ch == '<' -> ad++
                    ch == '>' && (i == 0 || stripped[i - 1] != '-') -> ad = (ad - 1).coerceAtLeast(0)
                    ad == 0 && ch == '(' -> break
                    ad == 0 && (ch == '{' || ch == '}' || ch == ';' || ch == '=') -> {
                        i = -1
                        break
                    }
                }
                i++
            }
            if (i < 0 || i >= n || stripped[i] != '(') continue
            val closeP = findMatching(stripped, i, '(', ')')
            var j = closeP + 1
            ad = 0
            var pd = 0
            var bodyStart = -1
            var bodyKind = '\u0000'
            while (j < n) {
                val ch = stripped[j]
                when {
                    ch == '(' -> pd++
                    ch == ')' -> pd = (pd - 1).coerceAtLeast(0)
                    ch == '<' -> ad++
                    ch == '>' && (j == 0 || stripped[j - 1] != '-') -> ad = (ad - 1).coerceAtLeast(0)
                    pd == 0 && ad == 0 -> {
                        if (ch == '{' || ch == '=') {
                            bodyStart = j
                            bodyKind = ch
                            break
                        }
                        if (ch == '}' || ch == ';') break
                        if (ch == '\n') {
                            var k = j + 1
                            while (k < n && stripped[k].isWhitespace()) k++
                            if (k < n && stripped[k] == '@') break
                            var k2 = k
                            while (k2 < n && (stripped[k2].isLetterOrDigit() || stripped[k2] == '_')) k2++
                            if (stripped.substring(k, k2) in memberStartKeywords) break
                        }
                    }
                }
                j++
            }
            if (bodyKind == '{') {
                val bodyEnd = findMatching(stripped, bodyStart, '{', '}')
                funBodyStarts += bodyStart
                spans += ScopeSpan(bodyStart, bodyEnd, isSuspend)
            } else if (bodyKind == '=') {
                var k = bodyStart + 1
                var bd = 0
                var pd2 = 0
                while (k < n) {
                    val ch = stripped[k]
                    when {
                        ch == '{' -> bd++
                        ch == '}' -> {
                            if (bd == 0) break
                            bd--
                        }
                        ch == '(' -> pd2++
                        ch == ')' -> pd2 = (pd2 - 1).coerceAtLeast(0)
                        bd == 0 && pd2 == 0 && ch == '\n' -> {
                            var p2 = k + 1
                            while (p2 < n && (stripped[p2] == ' ' || stripped[p2] == '\t')) p2++
                            if (p2 < n && stripped[p2] == '@') break
                            var p3 = p2
                            while (p3 < n && (stripped[p3].isLetterOrDigit() || stripped[p3] == '_')) p3++
                            if (stripped.substring(p2, p3) in memberStartKeywords) break
                        }
                    }
                    k++
                }
                spans += ScopeSpan(bodyStart, k, isSuspend)
            }
        }

        // Anonymous and named object bodies are non-suspend contexts unless an inner suspend fun
        // or coroutine builder introduces a nested suspend span.
        for (match in objectKeywordRegex.findAll(stripped)) {
            var k = match.range.first - 1
            while (k >= 0 && stripped[k].isWhitespace()) k--
            if (k >= 0 && (stripped[k] == ':' || stripped[k] == '.')) continue
            var i = match.range.last + 1
            var pd = 0
            var ad = 0
            while (i < n) {
                val ch = stripped[i]
                when {
                    ch == '(' -> pd++
                    ch == ')' -> pd = (pd - 1).coerceAtLeast(0)
                    ch == '<' -> ad++
                    ch == '>' && (i == 0 || stripped[i - 1] != '-') -> ad = (ad - 1).coerceAtLeast(0)
                    pd == 0 && ad == 0 && ch == '{' -> {
                        val endB = findMatching(stripped, i, '{', '}')
                        spans += ScopeSpan(i, endB, false)
                        break
                    }
                    pd == 0 && ad == 0 && (ch == '}' || ch == ';' || ch == '=') -> break
                }
                i++
            }
        }

        for (match in builderRegex.findAll(stripped)) {
            if (match.range.first > 0 && stripped[match.range.first - 1] == '@') continue
            val prev = stripped.substring((match.range.first - 12).coerceAtLeast(0), match.range.first).trimEnd()
            if (prev.endsWith("fun")) continue
            var i = match.range.last + 1
            while (i < n && stripped[i].isWhitespace()) i++
            if (i < n && stripped[i] == '<') {
                i = findMatching(stripped, i, '<', '>') + 1
                while (i < n && stripped[i].isWhitespace()) i++
            }
            if (i < n && stripped[i] == '(') {
                i = findMatching(stripped, i, '(', ')') + 1
                while (i < n && stripped[i].isWhitespace()) i++
            }
            // Skip optional lambda label (e.g. `launch(Dispatchers.IO) label@{ ... }`).
            if (i < n && (stripped[i].isLetter() || stripped[i] == '_')) {
                var labelEnd = i
                while (labelEnd < n && (stripped[labelEnd].isLetterOrDigit() || stripped[labelEnd] == '_')) labelEnd++
                if (labelEnd < n && stripped[labelEnd] == '@') {
                    i = labelEnd + 1
                    while (i < n && stripped[i].isWhitespace()) i++
                }
            }
            if (i < n && stripped[i] == '{' && i !in funBodyStarts) {
                val endB = findMatching(stripped, i, '{', '}')
                spans += ScopeSpan(i, endB, true)
            }
        }

        spans.sortWith(compareBy<ScopeSpan> { it.start }.thenByDescending { it.end - it.start })
        return spans
    }

    private fun hasSuspendModifier(stripped: String, funPos: Int): Boolean {
        var idx = funPos - 1
        var isSuspend = false
        while (idx >= 0) {
            while (idx >= 0 && stripped[idx].isWhitespace()) idx--
            if (idx < 0) break
            if (stripped[idx] == ')') {
                var pd = 1
                idx--
                while (idx >= 0 && pd > 0) {
                    if (stripped[idx] == ')') pd++
                    else if (stripped[idx] == '(') pd--
                    idx--
                }
                while (idx >= 0 && stripped[idx].isWhitespace()) idx--
                while (idx >= 0 && (stripped[idx].isLetterOrDigit() || stripped[idx] in "_.:")) idx--
                if (idx >= 0 && stripped[idx] == '@') {
                    idx--
                    continue
                }
                break
            }
            if (stripped[idx].isLetterOrDigit() || stripped[idx] == '_') {
                val endTok = idx + 1
                while (idx >= 0 && (stripped[idx].isLetterOrDigit() || stripped[idx] in "_.:")) idx--
                val tok = stripped.substring(idx + 1, endTok)
                if (idx >= 0 && stripped[idx] == '@') {
                    idx--
                    continue
                }
                if (tok == "suspend") {
                    isSuspend = true
                    continue
                }
                if (tok in funModifiers) continue
                break
            }
            break
        }
        return isSuspend
    }

    private fun isInSuspendScope(pos: Int, spans: List<ScopeSpan>): Boolean {
        var state = false
        for (span in spans) {
            if (span.start > pos) break
            if (pos in span.start..span.end) {
                state = span.isSuspend
            }
        }
        return state
    }

    private fun hasPrecedingCancellationCatch(stripped: String, catchPos: Int): Boolean {
        var scan = catchPos - 1
        while (scan >= 0) {
            while (scan >= 0 && stripped[scan].isWhitespace()) scan--
            if (scan < 0 || stripped[scan] != '}') break
            var d = 1
            scan--
            while (scan >= 0 && d > 0) {
                if (stripped[scan] == '}') d++
                else if (stripped[scan] == '{') d--
                scan--
            }
            while (scan >= 0 && stripped[scan].isWhitespace()) scan--
            if (scan >= 0 && stripped[scan] == ')') {
                val pEnd = scan
                d = 1
                scan--
                while (scan >= 0 && d > 0) {
                    if (stripped[scan] == ')') d++
                    else if (stripped[scan] == '(') d--
                    scan--
                }
                val catchParam = stripped.substring((scan + 2).coerceAtMost(pEnd), pEnd)
                while (scan >= 0 && stripped[scan].isWhitespace()) scan--
                if (scan >= 4 && stripped.substring(scan - 4, scan + 1) == "catch") {
                    if (exactCancellationTypeRegex.containsMatchIn(catchParam)) return true
                    scan -= 5
                    continue
                }
            }
            break
        }
        return false
    }

    private fun rethrowsCaughtCancellation(body: String, catchVar: String): Boolean {
        if (catchVar == "_" || catchVar.isEmpty()) return false
        val escapedVar = Regex.escape(catchVar)
        val ceType = "(?:kotlinx\\.coroutines\\.|java\\.util\\.concurrent\\.)?CancellationException"

        val inlineIfThrow = Regex("\\bif\\s*\\(\\s*$escapedVar\\s+is\\s+$ceType\\s*\\)\\s*throw\\s+$escapedVar\\b")
        if (inlineIfThrow.containsMatchIn(body)) return true

        val blockIf = Regex("\\bif\\s*\\(\\s*$escapedVar\\s+is\\s+$ceType\\s*\\)\\s*\\{")
        for (match in blockIf.findAll(body)) {
            val openBrace = match.range.last
            val closeBrace = findMatching(body, openBrace, '{', '}')
            if (hasUnconditionalTopLevelThrow(body.substring(openBrace + 1, closeBrace))) return true
        }

        val negatedIf = Regex("\\bif\\s*\\(\\s*$escapedVar\\s+!is\\s+$ceType\\s*\\)")
        for (match in negatedIf.findAll(body)) {
            var i = match.range.last + 1
            while (i < body.length && body[i].isWhitespace()) i++
            if (i < body.length && body[i] == '{') {
                i = findMatching(body, i, '{', '}') + 1
            } else {
                var pd = 0
                while (i < body.length) {
                    when (body[i]) {
                        '(' -> pd++
                        ')' -> pd = (pd - 1).coerceAtLeast(0)
                        '\n', ';' -> if (pd == 0) break
                    }
                    if (pd == 0 && body.startsWith("else", i) &&
                        (i == 0 || !(body[i - 1].isLetterOrDigit() || body[i - 1] == '_')) &&
                        (i + 4 >= body.length || !(body[i + 4].isLetterOrDigit() || body[i + 4] == '_'))
                    ) {
                        break
                    }
                    i++
                }
            }
            while (i < body.length && body[i].isWhitespace()) i++
            if (body.startsWith("else", i) &&
                (i + 4 >= body.length || !(body[i + 4].isLetterOrDigit() || body[i + 4] == '_'))
            ) {
                var j = i + 4
                while (j < body.length && body[j].isWhitespace()) j++
                if (j < body.length && body[j] == '{') {
                    val closeBrace = findMatching(body, j, '{', '}')
                    if (hasUnconditionalTopLevelThrow(body.substring(j + 1, closeBrace))) return true
                } else if (Regex("^throw\\s+$escapedVar\\b").containsMatchIn(body.substring(j))) {
                    return true
                }
            }
        }

        val whenBranch = Regex("\\bis\\s+$ceType\\s*->\\s*")
        for (match in whenBranch.findAll(body)) {
            val afterArrow = match.range.last + 1
            if (afterArrow >= body.length) continue
            if (body[afterArrow] == '{') {
                val closeBrace = findMatching(body, afterArrow, '{', '}')
                if (hasUnconditionalTopLevelThrow(body.substring(afterArrow + 1, closeBrace))) return true
            } else if (Regex("^throw\\s+$escapedVar\\b").containsMatchIn(body.substring(afterArrow))) {
                return true
            }
        }

        return false
    }

    private fun hasUnconditionalTopLevelThrow(body: String): Boolean {
        var bd = 0
        var pd = 0
        var i = 0
        val n = body.length
        while (i < n) {
            when (body[i]) {
                '{' -> bd++
                '}' -> bd = (bd - 1).coerceAtLeast(0)
                '(' -> pd++
                ')' -> pd = (pd - 1).coerceAtLeast(0)
                't' -> if (bd == 0 &&
                    pd == 0 &&
                    body.startsWith("throw", i) &&
                    (i == 0 || !(body[i - 1].isLetterOrDigit() || body[i - 1] == '_')) &&
                    (i + 5 >= n || !(body[i + 5].isLetterOrDigit() || body[i + 5] == '_'))
                ) {
                    if (isUnconditionalStatementStart(body, i)) {
                        return true
                    }
                }
            }
            i++
        }
        return false
    }

    private fun isUnconditionalStatementStart(body: String, throwPos: Int): Boolean {
        var j = throwPos - 1
        while (j >= 0 && body[j].isWhitespace()) j--
        if (j < 0 || body[j] == ';' || body[j] == '{' || body[j] == '}') return true
        val hasNewline = '\n' in body.substring(j + 1, throwPos)
        val prevCh = body[j]
        if (prevCh == ':' && j > 0 && body[j - 1] == '?') return false
        if (prevCh == '>' && j > 0 && body[j - 1] == '-') return false
        if (prevCh == '&' || prevCh == '|' || prevCh == '=') return false
        if (prevCh == ')') {
            var p = j - 1
            var depth = 1
            while (p >= 0 && depth > 0) {
                if (body[p] == ')') depth++
                else if (body[p] == '(') depth--
                p--
            }
            while (p >= 0 && body[p].isWhitespace()) p--
            val kwEnd = p + 1
            while (p >= 0 && (body[p].isLetterOrDigit() || body[p] == '_')) p--
            val kw = body.substring(p + 1, kwEnd)
            return kw !in conditionalControlKeywords && hasNewline
        }
        var p = j
        while (p >= 0 && (body[p].isLetterOrDigit() || body[p] == '_')) p--
        val kw = body.substring(p + 1, j + 1)
        return kw != "else" && hasNewline
    }

    private fun findMatching(text: String, openPos: Int, openCh: Char, closeCh: Char): Int {
        var depth = 1
        var i = openPos + 1
        val n = text.length
        while (i < n && depth > 0) {
            if (text[i] == openCh) depth++
            else if (text[i] == closeCh) depth--
            i++
        }
        return if (depth == 0) i - 1 else (n - 1).coerceAtLeast(openPos)
    }

    fun collectDeclaredTypeFqcns(stripped: String): Set<String> {
        val pkg = packageRegex.find(stripped)?.groupValues?.get(1) ?: return emptySet()
        val declared = hashSetOf<String>()
        var braceDepth = 0
        var parenDepth = 0
        val enclosing = ArrayDeque<Pair<Int, String>>()
        var pendingType: String? = null
        var i = 0
        val n = stripped.length
        while (i < n) {
            val ch = stripped[i]
            when {
                ch == '(' -> {
                    parenDepth++
                    i++
                }
                ch == ')' -> {
                    parenDepth = (parenDepth - 1).coerceAtLeast(0)
                    i++
                }
                ch == '{' -> {
                    braceDepth++
                    if (pendingType != null && parenDepth == 0) {
                        enclosing.addLast(braceDepth to pendingType)
                        pendingType = null
                    }
                    i++
                }
                ch == '}' -> {
                    pendingType = null
                    while (enclosing.isNotEmpty() && enclosing.last().first >= braceDepth) {
                        enclosing.removeLast()
                    }
                    braceDepth = (braceDepth - 1).coerceAtLeast(0)
                    i++
                }
                (ch == ';' || ch == '=') && parenDepth == 0 -> {
                    pendingType = null
                    i++
                }
                (ch.isLetter() || ch == '_') && parenDepth == 0 -> {
                    var j = i
                    while (j < n && (stripped[j].isLetterOrDigit() || stripped[j] == '_')) j++
                    val tok = stripped.substring(i, j)
                    if (tok == "class" || tok == "interface" || tok == "object" || tok == "typealias") {
                        pendingType = null
                        var k = i - 1
                        while (k >= 0 && stripped[k].isWhitespace()) k--
                        if (k >= 0 && (stripped[k] == ':' || stripped[k] == '.')) {
                            i = j
                            continue
                        }
                        var k2 = j
                        while (k2 < n && stripped[k2].isWhitespace()) k2++
                        if (k2 < n && (stripped[k2].isLetter() || stripped[k2] == '_')) {
                            var k3 = k2
                            while (k3 < n && (stripped[k3].isLetterOrDigit() || stripped[k3] == '_')) k3++
                            val name = stripped.substring(k2, k3)
                            if (name != "by" && name != "where" && name != "constructor" && name != "object") {
                                val fqcn = buildString {
                                    append(pkg)
                                    for ((_, enc) in enclosing) {
                                        append('.').append(enc)
                                    }
                                    append('.').append(name)
                                }
                                declared += fqcn
                                if (tok != "typealias") {
                                    pendingType = name
                                }
                            }
                            i = k3
                            continue
                        }
                    } else if (tok in declStopWords) {
                        pendingType = null
                    }
                    i = j
                }
                else -> i++
            }
        }
        return declared
    }
}
