package com.amplayer.navidrome.hygiene

import java.io.File

/**
 * Read-only preview and explicit fail-closed baseline tightener.
 * Ordinary unit tests only invoke read-only evaluation/preview APIs; writing requires explicit
 * opt-in (`apply = true` or CLI `--apply`) and aborts the whole batch if any scan error, format
 * error, regression, new violation, or ambiguous manual-review entry exists.
 */
internal object HygieneBaselineTightener {

    fun preview(
        repoRoot: File,
        kind: BaselineKind,
        baselineFile: File = kind.baselineFile(repoRoot),
        requireCoreDir: Boolean = true,
        fileReader: (File) -> String = { it.readText() },
        baselineReader: (File) -> String = { it.readText() },
    ): TightenPreview {
        val (parsed, report) = HygieneMetricCollector.evaluate(
            repoRoot = repoRoot,
            kind = kind,
            baselineFile = baselineFile,
            requireCoreDir = requireCoreDir,
            fileReader = fileReader,
            baselineReader = baselineReader,
        )
        val reasons = buildRefusalReasons(report)
        val canApply = reasons.isEmpty()
        val hasChanges = canApply && report.hasTighteningDrift
        val rendered = if (canApply) {
            HygieneBaselineComparator.renderTightenedBaseline(parsed, report)
        } else {
            null
        }
        return TightenPreview(
            kind = kind,
            baselineFile = baselineFile,
            report = report,
            canApply = canApply,
            hasChanges = hasChanges,
            renderedContent = rendered,
            refusalReasons = reasons,
        )
    }

    fun previewAll(
        repoRoot: File,
        kinds: List<BaselineKind> = BaselineKind.entries,
        requireCoreDir: Boolean = true,
        fileReader: (File) -> String = { it.readText() },
        baselineReader: (File) -> String = { it.readText() },
    ): List<TightenPreview> = kinds.map { kind ->
        preview(
            repoRoot = repoRoot,
            kind = kind,
            baselineFile = kind.baselineFile(repoRoot),
            requireCoreDir = requireCoreDir,
            fileReader = fileReader,
            baselineReader = baselineReader,
        )
    }

    fun tightenAll(
        repoRoot: File,
        kinds: List<BaselineKind> = BaselineKind.entries,
        apply: Boolean = false,
        requireCoreDir: Boolean = true,
        fileReader: (File) -> String = { it.readText() },
        baselineReader: (File) -> String = { it.readText() },
    ): List<TightenOutcome> {
        val previews = previewAll(
            repoRoot = repoRoot,
            kinds = kinds,
            requireCoreDir = requireCoreDir,
            fileReader = fileReader,
            baselineReader = baselineReader,
        )
        val batchBlockers = previews.flatMap { preview ->
            preview.refusalReasons.map { reason -> "${preview.kind.fileName}: $reason" }
        }
        if (batchBlockers.isNotEmpty()) {
            return previews.map { preview ->
                TightenOutcome(
                    kind = preview.kind,
                    baselineFile = preview.baselineFile,
                    status = TightenStatus.REFUSED,
                    report = preview.report,
                    changed = false,
                    refusalReasons = if (preview.refusalReasons.isNotEmpty()) {
                        preview.refusalReasons
                    } else {
                        listOf("Batch write aborted due to blocking issues in another baseline: ${batchBlockers.joinToString("; ")}")
                    },
                )
            }
        }

        return previews.map { preview ->
            if (!preview.hasChanges) {
                TightenOutcome(
                    kind = preview.kind,
                    baselineFile = preview.baselineFile,
                    status = TightenStatus.NO_CHANGES,
                    report = preview.report,
                    changed = false,
                    refusalReasons = emptyList(),
                )
            } else if (!apply) {
                TightenOutcome(
                    kind = preview.kind,
                    baselineFile = preview.baselineFile,
                    status = TightenStatus.PREVIEW_READY,
                    report = preview.report,
                    changed = false,
                    refusalReasons = emptyList(),
                )
            } else {
                val content = requireNotNull(preview.renderedContent)
                preview.baselineFile.writeText(content, Charsets.UTF_8)
                TightenOutcome(
                    kind = preview.kind,
                    baselineFile = preview.baselineFile,
                    status = TightenStatus.APPLIED,
                    report = preview.report,
                    changed = true,
                    refusalReasons = emptyList(),
                )
            }
        }
    }

    private fun buildRefusalReasons(report: BaselineComparisonReport): List<String> = buildList {
        if (report.scanErrors.isNotEmpty()) {
            add("scan incomplete or failed (${report.scanErrors.size} error(s))")
        }
        if (report.formatErrors.isNotEmpty()) {
            add("baseline format errors (${report.formatErrors.size} error(s))")
        }
        if (report.added.isNotEmpty()) {
            add("new violations present (${report.added.size})")
        }
        if (report.increased.isNotEmpty()) {
            add("regressed entries present (${report.increased.size})")
        }
        if (report.manualReview.isNotEmpty()) {
            add("manual review required for ambiguous keys (${report.manualReview.size})")
        }
    }

    /**
     * Explicit CLI entry point for baseline preview/tightening.
     * Defaults to read-only preview (`--preview`); only writes files when `--apply` is passed.
     */
    @JvmStatic
    fun main(args: Array<String>) {
        val apply = "--apply" in args
        val repoRootIdx = args.indexOf("--repo-root")
        val repoRoot = if (repoRootIdx >= 0 && repoRootIdx + 1 < args.size) {
            File(args[repoRootIdx + 1]).canonicalFile
        } else {
            KotlinHygieneScanner.resolveRepoRoot()
        }
        val outcomes = tightenAll(repoRoot = repoRoot, apply = apply)
        for (outcome in outcomes) {
            println("[${outcome.status}] ${outcome.kind.fileName} (changed=${outcome.changed})")
            println(outcome.report.formatSummary())
            if (outcome.refusalReasons.isNotEmpty()) {
                println("Refused: ${outcome.refusalReasons.joinToString("; ")}")
            }
        }
        if (outcomes.any { it.status == TightenStatus.REFUSED }) {
            throw IllegalStateException("Hygiene baseline tightening refused due to blocking issues.")
        }
    }
}
