package com.amplayer.navidrome.hygiene

import java.io.File

internal enum class HistoryGuardStatus { PASS, VIOLATION, BASE_UNAVAILABLE }

internal enum class HistoryCheckMode { AUTO, WORKING_TREE, COMMIT_RANGE }

internal enum class HistoryViolationKind {
    FORMAT_ERROR,
    MISSING_BASELINE_FILE,
    QUOTA_INCREASED,
    NEW_ENTRY_ADDED,
    ZERO_BASELINE_DEGRADATION,
    OVERLOAD_AMBIGUOUS_OR_TAMPERED,
    UNTRACKED_BASELINE_FILE,
}

internal data class HistoryViolation(
    val baselineFile: String,
    val candidateLabel: String,
    val kind: HistoryViolationKind,
    val key: String,
    val baseValue: Int?,
    val candidateValue: Int?,
    val detail: String,
)

internal data class HistoryBaselineComparison(
    val kind: BaselineKind,
    val candidateLabel: String,
    val violations: List<HistoryViolation>,
    val loweredCount: Int,
    val removedCount: Int,
) {
    val isClean: Boolean get() = violations.isEmpty()
}

internal data class HistoryCheckRequest(
    val repoRoot: File,
    val mode: HistoryCheckMode = HistoryCheckMode.AUTO,
    val explicitBaseRef: String? = null,
    val targetBranch: String? = null,
    val beforeSha: String? = null,
    val headRef: String = "HEAD",
    val kinds: List<BaselineKind> = BaselineKind.entries,
)

internal data class HistoryGuardResult(
    val status: HistoryGuardStatus,
    val resolvedBaseSha: String? = null,
    val resolvedBaseDescription: String? = null,
    val checkedTargets: List<String> = emptyList(),
    val comparisons: List<HistoryBaselineComparison> = emptyList(),
    val extraViolations: List<HistoryViolation> = emptyList(),
    val unavailableReason: String? = null,
) {
    val allViolations: List<HistoryViolation>
        get() = comparisons.flatMap { it.violations } + extraViolations

    fun formatReport(): String = buildString {
        appendLine("Historical Baseline Guard: $status")
        resolvedBaseSha?.let { appendLine("Trusted base: $it (${resolvedBaseDescription.orEmpty()})") }
        if (checkedTargets.isNotEmpty()) appendLine("Checked targets: ${checkedTargets.joinToString(", ")}")
        unavailableReason?.let { appendLine("Base unavailable: $it") }
        if (allViolations.isNotEmpty()) {
            appendLine("Violations (${allViolations.size}):")
            allViolations.forEach { v ->
                appendLine(
                    "  [${v.kind}] ${v.baselineFile} (${v.candidateLabel}) ${v.key} " +
                        "(base=${v.baseValue ?: "none"}, candidate=${v.candidateValue ?: "none"}) — ${v.detail}",
                )
            }
        } else if (status == HistoryGuardStatus.PASS) {
            appendLine(
                "Clean (0 violations; lowered=${comparisons.sumOf { it.loweredCount }}, " +
                    "removed=${comparisons.sumOf { it.removedCount }} across ${comparisons.size} comparison(s))",
            )
        }
    }.trimEnd()
}

/**
 * Compares candidate hygiene baselines against a trusted historical Git base to prevent
 * simultaneous source-and-baseline inflation. Never runs `git fetch` or silently passes
 * when trusted history is unavailable.
 */
internal object HygieneBaselineHistoryGuard {

    private const val HYGIENE_DIR_REL = "app/src/test/resources/hygiene"
    private val ZERO_BASELINE_KINDS = setOf(BaselineKind.COROUTINE_CANCELLATION, BaselineKind.GHOST_DOC_REFS)
    private val ALL_ZERO_SHA_REGEX = Regex("^0+$")

    private data class GitOutput(val exitCode: Int, val stdout: String, val stderr: String)
    private data class ResolvedBase(val sha: String, val description: String)
    private data class OverloadEntry(val key: String, val ordinal: Int, val value: Int)

    fun compareHistoricalBaselines(
        kind: BaselineKind,
        baseParsed: ParsedBaseline,
        candidateParsed: ParsedBaseline,
        candidateLabel: String = "candidate",
    ): HistoryBaselineComparison {
        val violations = mutableListOf<HistoryViolation>()
        val isZeroBaseline = kind in ZERO_BASELINE_KINDS

        baseParsed.formatErrors.forEach { err ->
            violations += HistoryViolation(
                kind.fileName, "trusted base", HistoryViolationKind.FORMAT_ERROR,
                "${err.sourceName}:${err.lineNumber}", null, null,
                "Malformed trusted base line: ${err.reason} ('${err.rawLine}')",
            )
        }
        candidateParsed.formatErrors.forEach { err ->
            violations += HistoryViolation(
                kind.fileName, candidateLabel, HistoryViolationKind.FORMAT_ERROR,
                "${err.sourceName}:${err.lineNumber}", null, null,
                "Malformed candidate baseline line: ${err.reason} ('${err.rawLine}')",
            )
        }

        var loweredCount = 0
        var removedCount = 0
        for ((key, candVal) in candidateParsed.entries) {
            val baseVal = baseParsed.entries[key]
            when {
                baseVal == null -> violations += HistoryViolation(
                    kind.fileName, candidateLabel,
                    if (isZeroBaseline) HistoryViolationKind.ZERO_BASELINE_DEGRADATION else HistoryViolationKind.NEW_ENTRY_ADDED,
                    key, if (isZeroBaseline) 0 else null, candVal,
                    if (isZeroBaseline) "Zero-baseline degradation: new entry '$key=$candVal' is forbidden."
                    else "New baseline entry '$key=$candVal' cannot be added against trusted history.",
                )
                candVal > baseVal -> violations += HistoryViolation(
                    kind.fileName, candidateLabel,
                    if (isZeroBaseline) HistoryViolationKind.ZERO_BASELINE_DEGRADATION else HistoryViolationKind.QUOTA_INCREASED,
                    key, baseVal, candVal,
                    "Baseline quota increased from $baseVal to $candVal (monotonic decrease required).",
                )
                candVal < baseVal -> loweredCount++
            }
        }
        baseParsed.entries.keys.forEach { if (it !in candidateParsed.entries) removedCount++ }

        if (kind == BaselineKind.COMPOSABLE_PARAM_COUNT) {
            checkComposableOverloadTampering(baseParsed.entries, candidateParsed.entries, candidateLabel, violations)
        }

        return HistoryBaselineComparison(kind, candidateLabel, violations, loweredCount, removedCount)
    }

    fun evaluate(request: HistoryCheckRequest): HistoryGuardResult {
        val repoRoot = request.repoRoot
        if (!repoRoot.isDirectory) return baseUnavailable("Repository root does not exist: ${repoRoot.path}")
        val inside = runGit(repoRoot, "rev-parse", "--is-inside-work-tree")
        if (inside.exitCode != 0 || inside.stdout.trim() != "true") {
            return baseUnavailable("Directory is not a Git working tree: ${repoRoot.path}")
        }
        val headCommit = runGit(repoRoot, "rev-parse", "--verify", "--quiet", "${request.headRef}^{commit}")
        val headSha = headCommit.stdout.trim()
        if (headCommit.exitCode != 0 || headSha.isEmpty()) {
            return baseUnavailable("Unable to resolve '${request.headRef}' to a valid local commit.")
        }
        val isShallow = runGit(repoRoot, "rev-parse", "--is-shallow-repository").stdout.trim() == "true"

        val (resolvedBase, unavailableReason) = resolveTrustedBase(request, headSha, isShallow)
        if (resolvedBase == null) {
            return baseUnavailable(unavailableReason ?: "Trusted historical base is unavailable.")
        }

        val baseParsedByKind = linkedMapOf<BaselineKind, ParsedBaseline>()
        for (kind in request.kinds) {
            val relPath = "$HYGIENE_DIR_REL/${kind.fileName}"
            val showBase = runGit(repoRoot, "show", "${resolvedBase.sha}:$relPath")
            if (showBase.exitCode != 0) {
                return HistoryGuardResult(
                    status = HistoryGuardStatus.BASE_UNAVAILABLE,
                    resolvedBaseSha = resolvedBase.sha,
                    resolvedBaseDescription = resolvedBase.description,
                    unavailableReason = "Trusted base ${resolvedBase.sha} does not contain '$relPath'.",
                )
            }
            baseParsedByKind[kind] = HygieneBaselineParser.parseIntBaseline(showBase.stdout, kind.fileName, kind)
        }

        val comparisons = mutableListOf<HistoryBaselineComparison>()
        val extraViolations = mutableListOf<HistoryViolation>()
        val checkedTargets = linkedSetOf<String>()

        val checkHeadCommit = resolvedBase.sha != headSha || request.mode == HistoryCheckMode.COMMIT_RANGE
        val checkLocalState = request.mode != HistoryCheckMode.COMMIT_RANGE

        if (checkHeadCommit) {
            checkedTargets += request.headRef
            for (kind in request.kinds) {
                val relPath = "$HYGIENE_DIR_REL/${kind.fileName}"
                val showHead = runGit(repoRoot, "show", "$headSha:$relPath")
                if (showHead.exitCode != 0) {
                    extraViolations += missingFileViolation(kind, request.headRef, relPath)
                } else {
                    val cand = HygieneBaselineParser.parseIntBaseline(showHead.stdout, kind.fileName, kind)
                    comparisons += compareHistoricalBaselines(kind, baseParsedByKind.getValue(kind), cand, request.headRef)
                }
            }
        }

        if (checkLocalState) {
            checkedTargets += "staged index"
            checkedTargets += "working tree"

            for (kind in request.kinds) {
                val relPath = "$HYGIENE_DIR_REL/${kind.fileName}"
                val showStaged = runGit(repoRoot, "show", ":$relPath")
                if (showStaged.exitCode != 0) {
                    extraViolations += missingFileViolation(kind, "staged index", relPath)
                } else {
                    val staged = HygieneBaselineParser.parseIntBaseline(showStaged.stdout, kind.fileName, kind)
                    comparisons += compareHistoricalBaselines(kind, baseParsedByKind.getValue(kind), staged, "staged index")
                }

                val diskFile = File(repoRoot, relPath)
                if (!diskFile.isFile) {
                    extraViolations += missingFileViolation(kind, "working tree", relPath)
                } else {
                    val diskText = runCatching { diskFile.readText() }.getOrElse { err ->
                        extraViolations += HistoryViolation(
                            kind.fileName, "working tree", HistoryViolationKind.MISSING_BASELINE_FILE,
                            relPath, null, null,
                            "Unable to read baseline file '$relPath': ${err.message ?: err::class.simpleName}",
                        )
                        null
                    }
                    if (diskText != null) {
                        val disk = HygieneBaselineParser.parseIntBaseline(diskText, kind.fileName, kind)
                        comparisons += compareHistoricalBaselines(kind, baseParsedByKind.getValue(kind), disk, "working tree")
                    }
                }
            }

            val untracked = runGit(repoRoot, "ls-files", "--others", "--exclude-standard", "--", HYGIENE_DIR_REL)
            if (untracked.exitCode == 0) {
                untracked.stdout.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach { relPath ->
                    extraViolations += HistoryViolation(
                        relPath.substringAfterLast('/'), "working tree", HistoryViolationKind.UNTRACKED_BASELINE_FILE,
                        relPath, null, null, "Untracked file under $HYGIENE_DIR_REL/ is forbidden: '$relPath'.",
                    )
                }
            }
        }

        val status = if (comparisons.all { it.isClean } && extraViolations.isEmpty()) {
            HistoryGuardStatus.PASS
        } else {
            HistoryGuardStatus.VIOLATION
        }
        return HistoryGuardResult(
            status = status,
            resolvedBaseSha = resolvedBase.sha,
            resolvedBaseDescription = resolvedBase.description,
            checkedTargets = checkedTargets.toList(),
            comparisons = comparisons,
            extraViolations = extraViolations,
        )
    }

    private fun resolveTrustedBase(
        request: HistoryCheckRequest,
        headSha: String,
        isShallow: Boolean,
    ): Pair<ResolvedBase?, String?> {
        val repoRoot = request.repoRoot
        val explicitSelectorCount = listOfNotNull(request.beforeSha, request.explicitBaseRef, request.targetBranch).size
        if (explicitSelectorCount > 1) {
            return null to "Specify at most one of --before-sha, --base, or --target-branch."
        }

        if (request.beforeSha != null) {
            val rawSha = request.beforeSha.trim()
            if (rawSha.isEmpty() || ALL_ZERO_SHA_REGEX.matches(rawSha)) {
                return null to "Push event before-SHA '$rawSha' is empty or all-zero; no trusted prior commit exists."
            }
            val verified = runGit(repoRoot, "rev-parse", "--verify", "--quiet", "$rawSha^{commit}")
            val sha = verified.stdout.trim()
            if (verified.exitCode != 0 || sha.isEmpty()) {
                val note = if (isShallow) " (shallow clone lacks full history)" else ""
                return null to "Before-SHA '$rawSha' is not present in local Git history$note."
            }
            return ResolvedBase(sha, "push before-SHA $rawSha") to null
        }

        if (request.explicitBaseRef != null) {
            val rawRef = request.explicitBaseRef.trim()
            if (rawRef.isEmpty()) return null to "Explicit base ref is empty."
            val verified = runGit(repoRoot, "rev-parse", "--verify", "--quiet", "$rawRef^{commit}")
            val sha = verified.stdout.trim()
            if (verified.exitCode != 0 || sha.isEmpty()) {
                val note = if (isShallow) " (shallow clone)" else ""
                return null to "Explicit base ref '$rawRef' could not be resolved locally$note."
            }
            return ResolvedBase(sha, "explicit base $rawRef") to null
        }

        if (request.targetBranch != null) {
            val target = request.targetBranch.trim()
            if (target.isEmpty()) return null to "Target branch name is empty."
            val targetCommit = runGit(repoRoot, "rev-parse", "--verify", "--quiet", "$target^{commit}")
            if (targetCommit.exitCode != 0 || targetCommit.stdout.trim().isEmpty()) {
                val note = if (isShallow) " (shallow clone)" else ""
                return null to "Trusted target branch '$target' is unavailable locally$note; refusing to trust candidate baseline alone."
            }
            val mergeBase = runGit(repoRoot, "merge-base", target, headSha)
            val mbSha = mergeBase.stdout.trim()
            if (mergeBase.exitCode != 0 || mbSha.isEmpty()) {
                val note = if (isShallow) " (shallow clone boundary)" else ""
                return null to "Unable to compute merge-base between '$target' and '${request.headRef}'$note."
            }
            return ResolvedBase(mbSha, "merge-base($target, ${request.headRef})") to null
        }

        if (isShallow) {
            return null to "Repository is a shallow clone; trusted historical base is unavailable without full history or an explicit verified base."
        }
        if (request.mode == HistoryCheckMode.COMMIT_RANGE) {
            return null to "Commit-range check requires --base, --target-branch, or --before-sha (never falls back to HEAD~1 alone)."
        }
        if (request.mode == HistoryCheckMode.WORKING_TREE) {
            return ResolvedBase(headSha, "HEAD (working tree & index check)") to null
        }

        // AUTO mode with no explicit ref: fail closed on initial commit; otherwise use merge-base
        // with local main/origin/main when ahead on a branch, or HEAD for local uncommitted edits.
        if (runGit(repoRoot, "rev-parse", "--verify", "--quiet", "$headSha~1^{commit}").exitCode != 0) {
            return null to "Initial commit has no prior Git history; trusted historical base is unavailable."
        }
        for (branch in listOf("main", "origin/main")) {
            if (runGit(repoRoot, "rev-parse", "--verify", "--quiet", "$branch^{commit}").exitCode != 0) continue
            val mb = runGit(repoRoot, "merge-base", branch, headSha)
            val mbSha = mb.stdout.trim()
            if (mb.exitCode == 0 && mbSha.isNotEmpty() && mbSha != headSha) {
                return ResolvedBase(mbSha, "auto merge-base($branch, ${request.headRef})") to null
            }
        }
        return ResolvedBase(headSha, "HEAD (local working tree & index)") to null
    }

    private fun checkComposableOverloadTampering(
        baseEntries: Map<String, Int>,
        candidateEntries: Map<String, Int>,
        candidateLabel: String,
        violations: MutableList<HistoryViolation>,
    ) {
        val baseGroups = groupOverloads(baseEntries)
        val candGroups = groupOverloads(candidateEntries)
        for (group in (baseGroups.keys + candGroups.keys).sorted()) {
            val baseList = baseGroups[group].orEmpty().sortedBy { it.ordinal }
            val candList = candGroups[group].orEmpty().sortedBy { it.ordinal }
            val isMulti = baseList.size > 1 || candList.size > 1 || baseList.any { it.ordinal > 1 } || candList.any { it.ordinal > 1 }
            if (!isMulti || candList.isEmpty()) continue

            if (candList.map { it.ordinal } != (1..candList.size).toList()) {
                violations += HistoryViolation(
                    BaselineKind.COMPOSABLE_PARAM_COUNT.fileName, candidateLabel,
                    HistoryViolationKind.OVERLOAD_AMBIGUOUS_OR_TAMPERED, group,
                    baseList.maxOfOrNull { it.value }, candList.maxOfOrNull { it.value },
                    "Non-contiguous #N overload indices in candidate: ${candList.map { it.key }}.",
                )
                continue
            }

            if (baseList.size > 1 && candList.size < baseList.size) {
                val minBaseQuota = baseList.minOf { it.value }
                val higher = candList.firstOrNull { it.value > minBaseQuota }
                if (higher != null) {
                    violations += HistoryViolation(
                        BaselineKind.COMPOSABLE_PARAM_COUNT.fileName, candidateLabel,
                        HistoryViolationKind.OVERLOAD_AMBIGUOUS_OR_TAMPERED, higher.key,
                        minBaseQuota, higher.value,
                        "Partial removal of multi-overload group '$group' leaves quota ${higher.value} above minimum historical overload quota $minBaseQuota; refusing silent quota transfer across overloads.",
                    )
                }
            }
        }
    }

    private fun groupOverloads(entries: Map<String, Int>): Map<String, List<OverloadEntry>> {
        val grouped = linkedMapOf<String, MutableList<OverloadEntry>>()
        for ((key, value) in entries) {
            val sep = key.indexOf("::")
            if (sep <= 0) continue
            val funcSpec = key.substring(sep + 2)
            val hashIdx = funcSpec.indexOf('#')
            val groupKey = if (hashIdx < 0) key else key.substring(0, sep + 2 + hashIdx)
            val ordinal = if (hashIdx < 0) 1 else (funcSpec.substring(hashIdx + 1).toIntOrNull() ?: continue)
            grouped.getOrPut(groupKey) { mutableListOf() } += OverloadEntry(key, ordinal, value)
        }
        return grouped
    }

    private fun baseUnavailable(reason: String) =
        HistoryGuardResult(status = HistoryGuardStatus.BASE_UNAVAILABLE, unavailableReason = reason)

    private fun missingFileViolation(kind: BaselineKind, label: String, relPath: String) =
        HistoryViolation(
            kind.fileName, label, HistoryViolationKind.MISSING_BASELINE_FILE,
            relPath, null, null, "Baseline file '$relPath' is missing from $label.",
        )

    private fun runGit(repoRoot: File, vararg args: String): GitOutput {
        val process = ProcessBuilder(listOf("git") + args)
            .directory(repoRoot)
            .apply { environment()["GIT_OPTIONAL_LOCKS"] = "0" }
            .start()
        val stdout = process.inputStream.bufferedReader(Charsets.UTF_8).readText()
        val stderr = process.errorStream.bufferedReader(Charsets.UTF_8).readText()
        return GitOutput(process.waitFor(), stdout, stderr)
    }

    /**
     * Explicit CLI entry point for historical baseline anti-inflation verification.
     * Supports `--repo-root`, `--base`, `--target-branch`, `--before-sha`, and `--mode auto|working-tree|commit-range`.
     */
    @JvmStatic
    fun main(args: Array<String>) {
        fun option(flag: String): String? {
            val idx = args.indexOf(flag)
            return if (idx >= 0 && idx + 1 < args.size) args[idx + 1] else null
        }

        val repoRoot = option("--repo-root")?.let { File(it).canonicalFile } ?: KotlinHygieneScanner.resolveRepoRoot()
        val mode = when (option("--mode")?.lowercase()) {
            null, "auto" -> HistoryCheckMode.AUTO
            "working-tree" -> HistoryCheckMode.WORKING_TREE
            "commit-range" -> HistoryCheckMode.COMMIT_RANGE
            else -> throw IllegalArgumentException("Unsupported --mode value: ${option("--mode")}")
        }
        val result = evaluate(
            HistoryCheckRequest(
                repoRoot = repoRoot,
                mode = mode,
                explicitBaseRef = option("--base"),
                targetBranch = option("--target-branch"),
                beforeSha = option("--before-sha"),
            ),
        )
        println(result.formatReport())
        if (result.status != HistoryGuardStatus.PASS) {
            throw IllegalStateException("Historical baseline guard failed with status ${result.status}.")
        }
    }
}
