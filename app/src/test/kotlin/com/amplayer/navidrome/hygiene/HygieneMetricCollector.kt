package com.amplayer.navidrome.hygiene

import java.io.File

/**
 * Collects actual production metrics by reusing [KotlinHygieneScanner] directly.
 * Validates both `app/src/main` and `core/<module>/src/main` roots (and non-empty discovery in each)
 * so missing directories, partial roots, or read errors fail closed.
 */
internal object HygieneMetricCollector {

    private val DEAD_CODE_SUPPRESS_TOKENS = listOf(
        "UNUSED_VARIABLE",
        "UNUSED_PARAMETER",
        "UNUSED_EXPRESSION",
        "UNREACHABLE_CODE",
    )
    private val SUPPRESS_ANNOTATION_REGEX = Regex("@(?:file:)?Suppress\\s*\\(([^)]*)\\)")
    private val URL_REGEX = Regex("https?://\\S+")
    private val MARKDOWN_REF_REGEX = Regex("(?<![A-Za-z0-9_./-])([A-Za-z0-9_./-]+\\.md)\\b")
    private val IGNORED_MD_DIRS = setOf(".git", ".gradle", ".idea", ".kotlin", "build", "dist", "release", "third-party")

    fun collect(
        repoRoot: File,
        kind: BaselineKind,
        requireCoreDir: Boolean = true,
        fileReader: (File) -> String = { it.readText() },
    ): CollectedMetrics {
        val rootCheckErrors = validateScanRoots(repoRoot, requireCoreDir)
        if (rootCheckErrors.isNotEmpty()) {
            return CollectedMetrics(kind = kind, scannedFileCount = 0, scanErrors = rootCheckErrors)
        }

        val ktFiles = try {
            KotlinHygieneScanner.productionKotlinFiles(repoRoot)
        } catch (t: Throwable) {
            return CollectedMetrics(
                kind = kind,
                scannedFileCount = 0,
                scanErrors = listOf(
                    BaselineScanError(
                        path = repoRoot.path,
                        reason = "Failed to enumerate production Kotlin files: ${t.message ?: t::class.simpleName}",
                    ),
                ),
            )
        }

        val partialRootErrors = validateDiscoveredCoverage(repoRoot, ktFiles, requireCoreDir)
        if (partialRootErrors.isNotEmpty()) {
            return CollectedMetrics(kind = kind, scannedFileCount = ktFiles.size, scanErrors = partialRootErrors)
        }

        val scanErrors = mutableListOf<BaselineScanError>()
        val values = linkedMapOf<String, Int>()
        val details = linkedMapOf<String, String>()
        val composables = mutableListOf<ComposableParamInfo>()

        val existingMdBasenames = if (kind == BaselineKind.GHOST_DOC_REFS) {
            try {
                repoRoot.walkTopDown()
                    .onEnter { dir -> dir == repoRoot || dir.name !in IGNORED_MD_DIRS }
                    .filter { it.isFile && it.extension.equals("md", ignoreCase = true) }
                    .map { it.name }
                    .toSet()
            } catch (t: Throwable) {
                return CollectedMetrics(
                    kind = kind,
                    scannedFileCount = 0,
                    scanErrors = listOf(
                        BaselineScanError(
                            path = repoRoot.path,
                            reason = "Failed to index Markdown files: ${t.message ?: t::class.simpleName}",
                        ),
                    ),
                )
            }
        } else {
            emptySet()
        }

        for (file in ktFiles) {
            val relPath = file.relativeTo(repoRoot).invariantSeparatorsPath
            val rawText = try {
                fileReader(file)
            } catch (t: Throwable) {
                scanErrors += BaselineScanError(
                    path = relPath,
                    reason = "Failed to read file during scan: ${t.message ?: t::class.simpleName}",
                )
                continue
            }

            try {
                when (kind) {
                    BaselineKind.FILE_LINE_COUNT -> {
                        val lineCount = rawText.reader().readLines().size
                        values[relPath] = lineCount
                        details[relPath] = "$relPath:1"
                    }
                    BaselineKind.COMPOSABLE_PARAM_COUNT -> {
                        val stripped = KotlinHygieneScanner.stripCommentsAndStrings(rawText)
                        composables += KotlinHygieneScanner.parseComposableFunctions(relPath, stripped)
                    }
                    BaselineKind.COROUTINE_CANCELLATION -> {
                        val stripped = KotlinHygieneScanner.stripCommentsAndStrings(rawText)
                        val findings = KotlinHygieneScanner.scanCoroutineCancellationFindings(relPath, rawText, stripped)
                        for (findingKind in CoroutineFindingKind.entries) {
                            val kindFindings = findings.filter { it.kind == findingKind }
                            if (kindFindings.isNotEmpty()) {
                                val key = "$relPath|${findingKind.key}"
                                values[key] = kindFindings.size
                                details[key] = kindFindings.joinToString(", ") { "${it.relativePath}:${it.lineNumber}" }
                            }
                        }
                    }
                    BaselineKind.DEAD_CODE_SUPPRESS -> {
                        val noComments = KotlinHygieneScanner.stripCommentsOnly(rawText)
                        val findings = mutableListOf<SuppressFinding>()
                        for (match in SUPPRESS_ANNOTATION_REGEX.findAll(noComments)) {
                            val inner = match.groupValues[1]
                            val lineNo = KotlinHygieneScanner.lineNumberAt(noComments, match.range.first)
                            for (token in DEAD_CODE_SUPPRESS_TOKENS) {
                                if ("\"$token\"" in inner) {
                                    findings += SuppressFinding(relPath, lineNo, token)
                                }
                            }
                        }
                        if (findings.isNotEmpty()) {
                            values[relPath] = findings.size
                            details[relPath] = findings.joinToString(", ") { "${it.relativePath}:${it.lineNumber}(${it.token})" }
                        }
                    }
                    BaselineKind.GHOST_DOC_REFS -> {
                        val ghostHitsByRef = linkedMapOf<String, MutableList<Int>>()
                        for (comment in KotlinHygieneScanner.extractCommentLines(rawText)) {
                            val withoutUrls = URL_REGEX.replace(comment.text, " ")
                            for (match in MARKDOWN_REF_REGEX.findAll(withoutUrls)) {
                                val rawRef = match.groupValues[1].removePrefix("./")
                                val exists = if ('/' in rawRef) {
                                    File(repoRoot, rawRef).isFile
                                } else {
                                    File(repoRoot, rawRef).isFile || rawRef in existingMdBasenames
                                }
                                if (!exists) {
                                    ghostHitsByRef.getOrPut(rawRef) { mutableListOf() } += comment.lineNumber
                                }
                            }
                        }
                        for ((ref, lines) in ghostHitsByRef) {
                            val key = "$relPath::$ref"
                            values[key] = lines.size
                            details[key] = lines.joinToString(", ") { "$relPath:$it" }
                        }
                    }
                }
            } catch (t: Throwable) {
                scanErrors += BaselineScanError(
                    path = relPath,
                    reason = "Scanner error while analyzing file: ${t.message ?: t::class.simpleName}",
                )
            }
        }

        return CollectedMetrics(
            kind = kind,
            scannedFileCount = ktFiles.size,
            values = values,
            detailsByKey = details,
            composables = composables,
            scanErrors = scanErrors,
        )
    }

    fun evaluate(
        repoRoot: File,
        kind: BaselineKind,
        baselineFile: File = kind.baselineFile(repoRoot),
        requireCoreDir: Boolean = true,
        fileReader: (File) -> String = { it.readText() },
        baselineReader: (File) -> String = { it.readText() },
    ): Pair<ParsedBaseline, BaselineComparisonReport> {
        val baselineReadErrors = mutableListOf<BaselineScanError>()
        val parsed = if (!baselineFile.isFile) {
            ParsedBaseline(
                sourceName = baselineFile.name,
                lines = emptyList(),
                entries = emptyMap(),
                formatErrors = listOf(
                    BaselineFormatError(
                        sourceName = baselineFile.name,
                        lineNumber = 1,
                        rawLine = "",
                        reason = "Missing hygiene baseline file: ${baselineFile.absolutePath}",
                    ),
                ),
            )
        } else {
            val rawBaselineText = try {
                baselineReader(baselineFile)
            } catch (t: Throwable) {
                baselineReadErrors += BaselineScanError(
                    path = baselineFile.path,
                    reason = "Failed to read baseline file: ${t.message ?: t::class.simpleName}",
                )
                null
            }
            if (rawBaselineText == null) {
                ParsedBaseline(
                    sourceName = baselineFile.name,
                    lines = emptyList(),
                    entries = emptyMap(),
                    formatErrors = emptyList(),
                )
            } else {
                HygieneBaselineParser.parseIntBaseline(
                    text = rawBaselineText,
                    sourceName = baselineFile.name,
                    kind = kind,
                )
            }
        }

        val collected = collect(
            repoRoot = repoRoot,
            kind = kind,
            requireCoreDir = requireCoreDir,
            fileReader = fileReader,
        )
        val combinedScanErrors = baselineReadErrors + collected.scanErrors

        val report = when (kind) {
            BaselineKind.COMPOSABLE_PARAM_COUNT -> HygieneBaselineComparator.compareComposableBaseline(
                allComposables = collected.composables,
                parsedBaseline = parsed,
                defaultThreshold = kind.defaultThreshold,
                scanErrors = combinedScanErrors,
            )
            else -> HygieneBaselineComparator.compareBaseline(
                kind = kind,
                actualValues = collected.values,
                parsedBaseline = parsed,
                defaultThreshold = kind.defaultThreshold,
                scanErrors = combinedScanErrors,
                detailsByKey = collected.detailsByKey,
            )
        }
        return parsed to report
    }

    private fun validateScanRoots(repoRoot: File, requireCoreDir: Boolean): List<BaselineScanError> {
        val errors = mutableListOf<BaselineScanError>()
        if (!repoRoot.isDirectory) {
            errors += BaselineScanError(
                path = repoRoot.path,
                reason = "Repository root directory does not exist or is not readable.",
            )
            return errors
        }
        val appMain = File(repoRoot, "app/src/main")
        if (!appMain.isDirectory || !appMain.canRead()) {
            errors += BaselineScanError(
                path = "app/src/main",
                reason = "Missing or unreadable production source root: ${appMain.path}",
            )
        }
        if (requireCoreDir) {
            val coreDir = File(repoRoot, "core")
            if (!coreDir.isDirectory || !coreDir.canRead()) {
                errors += BaselineScanError(
                    path = "core",
                    reason = "Missing or unreadable core modules directory: ${coreDir.path}",
                )
            }
        }
        return errors
    }

    private fun validateDiscoveredCoverage(
        repoRoot: File,
        ktFiles: List<File>,
        requireCoreDir: Boolean,
    ): List<BaselineScanError> {
        val errors = mutableListOf<BaselineScanError>()
        val relPaths = ktFiles.map { it.relativeTo(repoRoot).invariantSeparatorsPath }
        if (relPaths.none { it.startsWith("app/src/main/") }) {
            errors += BaselineScanError(
                path = "app/src/main",
                reason = "Zero production .kt files discovered under app/src/main; refusing partial scan.",
            )
        }
        if (requireCoreDir && relPaths.none { it.startsWith("core/") }) {
            errors += BaselineScanError(
                path = "core",
                reason = "Zero production .kt files discovered under core/*/src/main; refusing partial scan.",
            )
        }
        return errors
    }
}
