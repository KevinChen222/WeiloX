package com.amplayer.navidrome.hygiene

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HygieneBaselineHistoryGuardTest {

    // --- Pure anti-inflation semantics ---

    @Test
    fun pureComparisonRejectsInflationNewEntriesZeroBaselineDegradationAndAllowsLoweringOrRemoval() {
        val baseLines = HygieneBaselineParser.parseIntBaseline(
            """
            # Base line counts
            app/src/main/kotlin/RaiseMe.kt=800
            app/src/main/kotlin/LowerMe.kt=1000
            app/src/main/kotlin/RemoveMe.kt=650
            """.trimIndent() + "\n",
            BaselineKind.FILE_LINE_COUNT.fileName,
            BaselineKind.FILE_LINE_COUNT,
        )
        val candLines = HygieneBaselineParser.parseIntBaseline(
            """
            # Candidate line counts
            app/src/main/kotlin/RaiseMe.kt=1200
            app/src/main/kotlin/LowerMe.kt=800
            app/src/main/kotlin/BrandNew.kt=600
            """.trimIndent() + "\n",
            BaselineKind.FILE_LINE_COUNT.fileName,
            BaselineKind.FILE_LINE_COUNT,
        )

        val lineCmp = HygieneBaselineHistoryGuard.compareHistoricalBaselines(
            kind = BaselineKind.FILE_LINE_COUNT,
            baseParsed = baseLines,
            candidateParsed = candLines,
            candidateLabel = "working tree",
        )
        assertFalse(lineCmp.isClean)
        assertEquals(1, lineCmp.loweredCount)
        assertEquals(1, lineCmp.removedCount)
        assertEquals(2, lineCmp.violations.size)
        assertTrue(lineCmp.violations.any { it.kind == HistoryViolationKind.QUOTA_INCREASED && it.key == "app/src/main/kotlin/RaiseMe.kt" && it.baseValue == 800 && it.candidateValue == 1200 })
        assertTrue(lineCmp.violations.any { it.kind == HistoryViolationKind.NEW_ENTRY_ADDED && it.key == "app/src/main/kotlin/BrandNew.kt" && it.candidateValue == 600 })

        // Clean tightening (lowering + removal only) passes.
        val cleanCandLines = HygieneBaselineParser.parseIntBaseline(
            """
            # Tightened
            app/src/main/kotlin/RaiseMe.kt=800
            app/src/main/kotlin/LowerMe.kt=800
            """.trimIndent() + "\n",
            BaselineKind.FILE_LINE_COUNT.fileName,
            BaselineKind.FILE_LINE_COUNT,
        )
        val cleanCmp = HygieneBaselineHistoryGuard.compareHistoricalBaselines(
            kind = BaselineKind.FILE_LINE_COUNT,
            baseParsed = baseLines,
            candidateParsed = cleanCandLines,
        )
        assertTrue(cleanCmp.isClean)
        assertEquals(1, cleanCmp.loweredCount)
        assertEquals(1, cleanCmp.removedCount)

        // Both zero-baselines (coroutine-cancellation & ghost-doc-refs) reject any new entry.
        val emptyCoro = HygieneBaselineParser.parseIntBaseline("# empty\n", BaselineKind.COROUTINE_CANCELLATION.fileName, BaselineKind.COROUTINE_CANCELLATION)
        val badCoro = HygieneBaselineParser.parseIntBaseline("app/src/main/kotlin/Foo.kt|runCatching=1\n", BaselineKind.COROUTINE_CANCELLATION.fileName, BaselineKind.COROUTINE_CANCELLATION)
        val coroCmp = HygieneBaselineHistoryGuard.compareHistoricalBaselines(BaselineKind.COROUTINE_CANCELLATION, emptyCoro, badCoro)
        assertEquals(HistoryViolationKind.ZERO_BASELINE_DEGRADATION, coroCmp.violations.single().kind)

        val emptyGhost = HygieneBaselineParser.parseIntBaseline("# empty\n", BaselineKind.GHOST_DOC_REFS.fileName, BaselineKind.GHOST_DOC_REFS)
        val badGhost = HygieneBaselineParser.parseIntBaseline("app/src/main/kotlin/Foo.kt::OLD.md=1\n", BaselineKind.GHOST_DOC_REFS.fileName, BaselineKind.GHOST_DOC_REFS)
        val ghostCmp = HygieneBaselineHistoryGuard.compareHistoricalBaselines(BaselineKind.GHOST_DOC_REFS, emptyGhost, badGhost)
        assertEquals(HistoryViolationKind.ZERO_BASELINE_DEGRADATION, ghostCmp.violations.single().kind)
    }

    @Test
    fun pureComparisonRejectsMalformedBaselinesAndSuspiciousComposableOverloadTampering() {
        val dupBase = HygieneBaselineParser.parseIntBaseline(
            "app/src/main/kotlin/A.kt=600\napp/src/main/kotlin/A.kt=700\n",
            BaselineKind.FILE_LINE_COUNT.fileName,
            BaselineKind.FILE_LINE_COUNT,
        )
        val validCand = HygieneBaselineParser.parseIntBaseline(
            "app/src/main/kotlin/A.kt=600\n",
            BaselineKind.FILE_LINE_COUNT.fileName,
            BaselineKind.FILE_LINE_COUNT,
        )
        val dupCmp = HygieneBaselineHistoryGuard.compareHistoricalBaselines(BaselineKind.FILE_LINE_COUNT, dupBase, validCand)
        assertTrue(dupCmp.violations.any { it.kind == HistoryViolationKind.FORMAT_ERROR })

        val baseOverloads = HygieneBaselineParser.parseIntBaseline(
            """
            app/src/main/kotlin/Card.kt::Card=25
            app/src/main/kotlin/Card.kt::Card#2=18
            """.trimIndent() + "\n",
            BaselineKind.COMPOSABLE_PARAM_COUNT.fileName,
            BaselineKind.COMPOSABLE_PARAM_COUNT,
        )

        // Overload #2 raised or #3 added -> rejected.
        val addedAndRaised = HygieneBaselineParser.parseIntBaseline(
            """
            app/src/main/kotlin/Card.kt::Card=25
            app/src/main/kotlin/Card.kt::Card#2=19
            app/src/main/kotlin/Card.kt::Card#3=17
            """.trimIndent() + "\n",
            BaselineKind.COMPOSABLE_PARAM_COUNT.fileName,
            BaselineKind.COMPOSABLE_PARAM_COUNT,
        )
        val raisedCmp = HygieneBaselineHistoryGuard.compareHistoricalBaselines(BaselineKind.COMPOSABLE_PARAM_COUNT, baseOverloads, addedAndRaised)
        assertTrue(raisedCmp.violations.any { it.kind == HistoryViolationKind.QUOTA_INCREASED && it.key.endsWith("Card#2") })
        assertTrue(raisedCmp.violations.any { it.kind == HistoryViolationKind.NEW_ENTRY_ADDED && it.key.endsWith("Card#3") })

        // Non-contiguous #2 left without #1 -> rejected.
        val nonContiguous = HygieneBaselineParser.parseIntBaseline(
            "app/src/main/kotlin/Card.kt::Card#2=18\n",
            BaselineKind.COMPOSABLE_PARAM_COUNT.fileName,
            BaselineKind.COMPOSABLE_PARAM_COUNT,
        )
        val nonContigCmp = HygieneBaselineHistoryGuard.compareHistoricalBaselines(BaselineKind.COMPOSABLE_PARAM_COUNT, baseOverloads, nonContiguous)
        assertTrue(nonContigCmp.violations.any { it.kind == HistoryViolationKind.OVERLOAD_AMBIGUOUS_OR_TAMPERED })

        // Partial deletion keeping Card=24 (> min base 18) -> rejected to prevent silent quota inheritance from Card to Card#2.
        val suspiciousPartialDelete = HygieneBaselineParser.parseIntBaseline(
            "app/src/main/kotlin/Card.kt::Card=24\n",
            BaselineKind.COMPOSABLE_PARAM_COUNT.fileName,
            BaselineKind.COMPOSABLE_PARAM_COUNT,
        )
        val partialDelCmp = HygieneBaselineHistoryGuard.compareHistoricalBaselines(BaselineKind.COMPOSABLE_PARAM_COUNT, baseOverloads, suspiciousPartialDelete)
        assertTrue(partialDelCmp.violations.any { it.kind == HistoryViolationKind.OVERLOAD_AMBIGUOUS_OR_TAMPERED })
    }

    // --- Scenario 1: Local uncommitted changes (HEAD vs staged index, working tree, untracked) ---

    @Test
    fun localUncommittedCheckCatchesWorkingTreeStagedIndexMissingFileAndUntrackedFiles() {
        withSyntheticGitRepo { repo ->
            // Initial + second commit so repo has normal history on main.
            writeAllBaselines(repo, lineContent = "# Lines\napp/src/main/kotlin/Foo.kt=800\n")
            gitCommitAll(repo, "initial baselines")
            File(repo, "README.md").writeText("# Demo\n")
            gitCommitAll(repo, "second commit")

            // Clean working tree passes.
            val clean = HygieneBaselineHistoryGuard.evaluate(HistoryCheckRequest(repoRoot = repo))
            assertEquals(HistoryGuardStatus.PASS, clean.status)

            // Simultaneous source + working-tree baseline inflation (800 -> 1200) is caught.
            writeBaseline(repo, BaselineKind.FILE_LINE_COUNT, "# Lines\napp/src/main/kotlin/Foo.kt=1200\n")
            val unstagedInflation = HygieneBaselineHistoryGuard.evaluate(HistoryCheckRequest(repoRoot = repo))
            assertEquals(HistoryGuardStatus.VIOLATION, unstagedInflation.status)
            assertTrue(unstagedInflation.allViolations.any { it.candidateLabel == "working tree" && it.kind == HistoryViolationKind.QUOTA_INCREASED })

            // Staged inflation (1200) even after working tree is reverted to 800 is STILL caught.
            runGitChecked(repo, "add", "app/src/test/resources/hygiene/file-line-count-baseline.txt")
            writeBaseline(repo, BaselineKind.FILE_LINE_COUNT, "# Lines\napp/src/main/kotlin/Foo.kt=800\n")
            val stagedInflation = HygieneBaselineHistoryGuard.evaluate(HistoryCheckRequest(repoRoot = repo))
            assertEquals(HistoryGuardStatus.VIOLATION, stagedInflation.status)
            assertTrue(stagedInflation.allViolations.any { it.candidateLabel == "staged index" && it.kind == HistoryViolationKind.QUOTA_INCREASED })

            // Restore index, then test untracked file under hygiene/.
            runGitChecked(repo, "reset", "HEAD", "--", "app/src/test/resources/hygiene/file-line-count-baseline.txt")
            File(repo, "app/src/test/resources/hygiene/rogue-baseline.txt").writeText("x=1\n")
            val untrackedRes = HygieneBaselineHistoryGuard.evaluate(HistoryCheckRequest(repoRoot = repo))
            assertEquals(HistoryGuardStatus.VIOLATION, untrackedRes.status)
            assertTrue(untrackedRes.allViolations.any { it.kind == HistoryViolationKind.UNTRACKED_BASELINE_FILE })
            File(repo, "app/src/test/resources/hygiene/rogue-baseline.txt").delete()

            // Deleting a candidate baseline file is rejected.
            BaselineKind.DEAD_CODE_SUPPRESS.baselineFile(repo).delete()
            val missingFileRes = HygieneBaselineHistoryGuard.evaluate(HistoryCheckRequest(repoRoot = repo))
            assertEquals(HistoryGuardStatus.VIOLATION, missingFileRes.status)
            assertTrue(missingFileRes.allViolations.any { it.kind == HistoryViolationKind.MISSING_BASELINE_FILE })
        }
    }

    // --- Scenario 2 & 4: Local multi-commit branch & PR check via merge-base ---

    @Test
    fun multiCommitBranchAndPrCheckUseMergeBaseAndCatchInflationCommittedTwoCommitsAgo() {
        withSyntheticGitRepo { repo ->
            writeAllBaselines(repo, lineContent = "# Lines\napp/src/main/kotlin/Foo.kt=800\n")
            val baseSha = gitCommitAll(repo, "trusted main baseline")

            // Branch off main, inflate baseline in commit 1, then add an unrelated commit 2.
            // Checking only HEAD~1 would miss commit 1; merge-base against main MUST catch it.
            runGitChecked(repo, "checkout", "-b", "feature/inflation")
            writeBaseline(repo, BaselineKind.FILE_LINE_COUNT, "# Lines\napp/src/main/kotlin/Foo.kt=1200\n")
            gitCommitAll(repo, "inflate baseline 800->1200")
            File(repo, "NOTES.txt").writeText("unrelated follow-up commit\n")
            gitCommitAll(repo, "unrelated commit on top")

            // Advance main independently so merge-base differs from main tip.
            runGitChecked(repo, "checkout", "main")
            File(repo, "MAIN_ONLY.txt").writeText("main moved forward\n")
            gitCommitAll(repo, "advance main")
            runGitChecked(repo, "checkout", "feature/inflation")

            val prResult = HygieneBaselineHistoryGuard.evaluate(
                HistoryCheckRequest(
                    repoRoot = repo,
                    targetBranch = "main",
                ),
            )
            assertEquals(HistoryGuardStatus.VIOLATION, prResult.status)
            assertEquals(baseSha, prResult.resolvedBaseSha)
            assertTrue(prResult.allViolations.any { it.candidateLabel == "HEAD" && it.kind == HistoryViolationKind.QUOTA_INCREASED && it.baseValue == 800 && it.candidateValue == 1200 })

            // Explicit --base stable SHA also catches it.
            val explicitBaseRes = HygieneBaselineHistoryGuard.evaluate(
                HistoryCheckRequest(
                    repoRoot = repo,
                    explicitBaseRef = baseSha,
                ),
            )
            assertEquals(HistoryGuardStatus.VIOLATION, explicitBaseRes.status)
            assertEquals(baseSha, explicitBaseRes.resolvedBaseSha)

            // Auto mode on feature branch off main also catches it via auto merge-base.
            val autoRes = HygieneBaselineHistoryGuard.evaluate(HistoryCheckRequest(repoRoot = repo))
            assertEquals(HistoryGuardStatus.VIOLATION, autoRes.status)
            assertEquals(baseSha, autoRes.resolvedBaseSha)

            // Missing target branch fails closed as BASE_UNAVAILABLE (never trusts candidate alone).
            val missingTarget = HygieneBaselineHistoryGuard.evaluate(
                HistoryCheckRequest(
                    repoRoot = repo,
                    targetBranch = "origin/does-not-exist",
                ),
            )
            assertEquals(HistoryGuardStatus.BASE_UNAVAILABLE, missingTarget.status)
        }
    }

    // --- Scenario 3: main push via --before-sha ---

    @Test
    fun mainPushBeforeShaValidatesCommitExistenceRejectsAllZeroShaAndDetectsInflation() {
        withSyntheticGitRepo { repo ->
            writeAllBaselines(repo, lineContent = "# Lines\napp/src/main/kotlin/Foo.kt=800\n")
            val beforeSha = gitCommitAll(repo, "base push")

            // All-zero SHA (new branch / initial push) -> BASE_UNAVAILABLE.
            val zeroShaRes = HygieneBaselineHistoryGuard.evaluate(
                HistoryCheckRequest(
                    repoRoot = repo,
                    beforeSha = "0000000000000000000000000000000000000000",
                ),
            )
            assertEquals(HistoryGuardStatus.BASE_UNAVAILABLE, zeroShaRes.status)

            // Unknown SHA -> BASE_UNAVAILABLE.
            val missingShaRes = HygieneBaselineHistoryGuard.evaluate(
                HistoryCheckRequest(
                    repoRoot = repo,
                    beforeSha = "deadbeefdeadbeefdeadbeefdeadbeefdeadbeef",
                ),
            )
            assertEquals(HistoryGuardStatus.BASE_UNAVAILABLE, missingShaRes.status)

            // Valid lowering push passes.
            writeBaseline(repo, BaselineKind.FILE_LINE_COUNT, "# Lines\napp/src/main/kotlin/Foo.kt=750\n")
            gitCommitAll(repo, "tighten baseline")
            val validLower = HygieneBaselineHistoryGuard.evaluate(
                HistoryCheckRequest(
                    repoRoot = repo,
                    beforeSha = beforeSha,
                    mode = HistoryCheckMode.COMMIT_RANGE,
                ),
            )
            assertEquals(HistoryGuardStatus.PASS, validLower.status)

            // Push introducing zero-baseline degradation fails.
            writeBaseline(repo, BaselineKind.COROUTINE_CANCELLATION, "# Coro\napp/src/main/kotlin/Foo.kt|broadCatch=1\n")
            gitCommitAll(repo, "add coroutine baseline entry")
            val degradedPush = HygieneBaselineHistoryGuard.evaluate(
                HistoryCheckRequest(
                    repoRoot = repo,
                    beforeSha = beforeSha,
                    mode = HistoryCheckMode.COMMIT_RANGE,
                ),
            )
            assertEquals(HistoryGuardStatus.VIOLATION, degradedPush.status)
            assertTrue(degradedPush.allViolations.any { it.kind == HistoryViolationKind.ZERO_BASELINE_DEGRADATION })
        }
    }

    // --- Scenario 5: Initial commit, shallow clone, non-git directory -> BASE_UNAVAILABLE ---

    @Test
    fun initialCommitShallowCloneAndNonGitDirectoryReportBaseUnavailableWithoutSilentPass() {
        // 1. Non-git directory
        val nonGitDir = Files.createTempDirectory("hygiene-non-git-").toFile()
        try {
            val nonGitRes = HygieneBaselineHistoryGuard.evaluate(HistoryCheckRequest(repoRoot = nonGitDir))
            assertEquals(HistoryGuardStatus.BASE_UNAVAILABLE, nonGitRes.status)
        } finally {
            nonGitDir.deleteRecursively()
        }

        // 2. Initial commit (no parent history) in AUTO mode -> BASE_UNAVAILABLE
        withSyntheticGitRepo { originRepo ->
            writeAllBaselines(originRepo, lineContent = "# Lines\napp/src/main/kotlin/Foo.kt=800\n")
            val firstSha = gitCommitAll(originRepo, "initial commit")

            val initialCommitRes = HygieneBaselineHistoryGuard.evaluate(HistoryCheckRequest(repoRoot = originRepo))
            assertEquals(HistoryGuardStatus.BASE_UNAVAILABLE, initialCommitRes.status)
            assertTrue(initialCommitRes.unavailableReason.orEmpty().contains("Initial commit"))

            // Add a second commit, then create a shallow clone (--depth 1 via file:// URL).
            writeBaseline(originRepo, BaselineKind.FILE_LINE_COUNT, "# Lines\napp/src/main/kotlin/Foo.kt=750\n")
            gitCommitAll(originRepo, "second commit")

            val shallowClone = Files.createTempDirectory("hygiene-shallow-").toFile()
            shallowClone.delete()
            try {
                runGitChecked(
                    requireNotNull(originRepo.parentFile),
                    "clone",
                    "--depth",
                    "1",
                    "file://${originRepo.absolutePath}",
                    shallowClone.absolutePath,
                )

                val shallowAuto = HygieneBaselineHistoryGuard.evaluate(HistoryCheckRequest(repoRoot = shallowClone))
                assertEquals(HistoryGuardStatus.BASE_UNAVAILABLE, shallowAuto.status)
                assertTrue(shallowAuto.unavailableReason.orEmpty().contains("shallow", ignoreCase = true))

                val shallowBeforeSha = HygieneBaselineHistoryGuard.evaluate(
                    HistoryCheckRequest(
                        repoRoot = shallowClone,
                        beforeSha = firstSha,
                    ),
                )
                assertEquals(HistoryGuardStatus.BASE_UNAVAILABLE, shallowBeforeSha.status)
                assertTrue(shallowBeforeSha.unavailableReason.orEmpty().contains("shallow", ignoreCase = true))
            } finally {
                shallowClone.deleteRecursively()
            }
        }
    }

    private fun withSyntheticGitRepo(block: (File) -> Unit) {
        val repoDir = Files.createTempDirectory("hygiene-history-test-").toFile()
        try {
            runGitChecked(repoDir, "init", "-b", "main")
            runGitChecked(repoDir, "config", "user.email", "hygiene-test@example.invalid")
            runGitChecked(repoDir, "config", "user.name", "Hygiene Test")
            runGitChecked(repoDir, "config", "commit.gpgsign", "false")
            block(repoDir)
        } finally {
            repoDir.deleteRecursively()
        }
    }

    private fun writeAllBaselines(
        repoRoot: File,
        lineContent: String = "# Lines\n",
        composableContent: String = "# Composables\n",
        coroutineContent: String = "# Coroutines\n",
        suppressContent: String = "# Suppress\n",
        ghostDocContent: String = "# Ghost\n",
    ) {
        writeBaseline(repoRoot, BaselineKind.FILE_LINE_COUNT, lineContent)
        writeBaseline(repoRoot, BaselineKind.COMPOSABLE_PARAM_COUNT, composableContent)
        writeBaseline(repoRoot, BaselineKind.COROUTINE_CANCELLATION, coroutineContent)
        writeBaseline(repoRoot, BaselineKind.DEAD_CODE_SUPPRESS, suppressContent)
        writeBaseline(repoRoot, BaselineKind.GHOST_DOC_REFS, ghostDocContent)
    }

    private fun writeBaseline(repoRoot: File, kind: BaselineKind, content: String): File {
        val file = kind.baselineFile(repoRoot)
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
        return file
    }

    private fun gitCommitAll(repoRoot: File, message: String): String {
        runGitChecked(repoRoot, "add", "-A")
        runGitChecked(repoRoot, "commit", "-m", message)
        return runGitChecked(repoRoot, "rev-parse", "HEAD").trim()
    }

    private fun runGitChecked(dir: File, vararg args: String): String {
        val process = ProcessBuilder(listOf("git") + args)
            .directory(dir)
            .apply { environment()["GIT_OPTIONAL_LOCKS"] = "0" }
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader(Charsets.UTF_8).readText()
        val exitCode = process.waitFor()
        require(exitCode == 0) { "git ${args.joinToString(" ")} failed (exit=$exitCode):\n$output" }
        return output
    }
}
