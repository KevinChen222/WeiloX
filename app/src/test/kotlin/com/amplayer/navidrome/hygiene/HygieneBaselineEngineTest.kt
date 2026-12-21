package com.amplayer.navidrome.hygiene

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HygieneBaselineEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // --- Parser strictness & duplicate-key rejection ---

    @Test
    fun parseIntBaselineRejectsDuplicateKeysEmptyNegativeNonIntAndMalformedLines() {
        val duplicateFile = tempFolder.newFile("dup-baseline.txt")
        duplicateFile.writeText(
            """
            # Header comment
            app/src/main/kotlin/Foo.kt=700
            app/src/main/kotlin/Foo.kt=900
            """.trimIndent() + "\n",
        )

        val parsedDup = HygieneBaselineParser.parseIntBaseline(
            text = duplicateFile.readText(),
            sourceName = duplicateFile.name,
            kind = BaselineKind.FILE_LINE_COUNT,
        )
        assertFalse("Duplicate key must be rejected", parsedDup.isValid)
        assertEquals(1, parsedDup.formatErrors.size)
        assertTrue(parsedDup.formatErrors.single().reason.contains("Duplicate baseline key"))
        assertEquals(700, parsedDup.entries["app/src/main/kotlin/Foo.kt"])

        val loadError = runCatching { KotlinHygieneScanner.loadIntBaseline(duplicateFile) }.exceptionOrNull()
        assertNotNull("loadIntBaseline must throw on duplicate keys instead of silently overwriting", loadError)
        assertTrue(loadError!!.message.orEmpty().contains("Duplicate baseline key"))

        val malformedText = """
            # Valid comment

            =500
            app/src/main/kotlin/EmptyVal.kt=
            app/src/main/kotlin/Negative.kt=-5
            app/src/main/kotlin/NonInt.kt=abc
            app/src/main/kotlin/Float.kt=12.5
            app/src/main/kotlin/NoEquals.kt
            app/src/main/kotlin/TwoEquals.kt=10=20
            app/src/main/kotlin/BadSuffix.kt::Card#0=20
            app/src/main/kotlin/BadSuffix2.kt::Card#1=20
            app/src/main/kotlin/BadSuffix3.kt::Card#abc=20
        """.trimIndent() + "\n"

        val parsedMalformed = HygieneBaselineParser.parseIntBaseline(
            text = malformedText,
            sourceName = "malformed.txt",
            kind = BaselineKind.COMPOSABLE_PARAM_COUNT,
        )
        assertFalse(parsedMalformed.isValid)
        assertEquals(10, parsedMalformed.formatErrors.size)
        assertTrue(parsedMalformed.entries.isEmpty())
    }

    @Test
    fun compareComposableBaselineReportsFormatErrorForMalformedKeysWhenParsedWithoutKind() {
        val looselyParsed = HygieneBaselineParser.parseIntBaseline(
            text = "app/src/main/kotlin/MissingSeparator.kt=20\n",
            sourceName = "composable-param-count-baseline.txt",
            kind = null,
        )
        assertTrue(looselyParsed.isValid)

        val report = HygieneBaselineComparator.compareComposableBaseline(
            allComposables = emptyList(),
            parsedBaseline = looselyParsed,
        )
        assertTrue(report.hasBlockingIssues)
        assertFalse(report.canAutoTighten)
        assertEquals(1, report.formatErrors.size)
        assertTrue(report.formatErrors.single().reason.contains("Malformed @Composable baseline key"))
    }

    // --- Row 1: New file 500/501 lines; new @Composable 15/16 params ---

    @Test
    fun newFileAndComposableThresholdBoundariesPassAtLimitAndRejectAboveLimit() {
        val emptyLineBaseline = HygieneBaselineParser.parseIntBaseline("# empty\n", "file.txt", BaselineKind.FILE_LINE_COUNT)
        val passLineReport = HygieneBaselineComparator.compareBaseline(
            kind = BaselineKind.FILE_LINE_COUNT,
            actualValues = mapOf("app/src/main/kotlin/Exact500.kt" to 500),
            parsedBaseline = emptyLineBaseline,
        )
        assertFalse(passLineReport.hasBlockingIssues)

        val failLineReport = HygieneBaselineComparator.compareBaseline(
            kind = BaselineKind.FILE_LINE_COUNT,
            actualValues = mapOf("app/src/main/kotlin/Over501.kt" to 501),
            parsedBaseline = emptyLineBaseline,
        )
        assertTrue(failLineReport.hasBlockingIssues)
        assertEquals(1, failLineReport.added.size)
        assertEquals("app/src/main/kotlin/Over501.kt", failLineReport.added.single().key)
        assertEquals(500, failLineReport.added.single().oldValue)
        assertEquals(501, failLineReport.added.single().newValue)
        assertEquals(BaselineAction.REJECT_NEW_VIOLATION, failLineReport.added.single().action)

        val emptyCompBaseline = HygieneBaselineParser.parseIntBaseline("# empty\n", "comp.txt", BaselineKind.COMPOSABLE_PARAM_COUNT)
        val passCompReport = HygieneBaselineComparator.compareComposableBaseline(
            allComposables = listOf(
                ComposableParamInfo("app/src/main/kotlin/Exact15.kt", "Exact15", 10, 15),
            ),
            parsedBaseline = emptyCompBaseline,
        )
        assertFalse(passCompReport.hasBlockingIssues)

        val failCompReport = HygieneBaselineComparator.compareComposableBaseline(
            allComposables = listOf(
                ComposableParamInfo("app/src/main/kotlin/Over16.kt", "Over16", 12, 16),
            ),
            parsedBaseline = emptyCompBaseline,
        )
        assertTrue(failCompReport.hasBlockingIssues)
        assertEquals(1, failCompReport.added.size)
        assertEquals("app/src/main/kotlin/Over16.kt::Over16", failCompReport.added.single().key)
        assertEquals(15, failCompReport.added.single().oldValue)
        assertEquals(16, failCompReport.added.single().newValue)
    }

    // --- Row 2: Old 1000 -> 800 while baseline stays 1000 ---

    @Test
    fun shrunkFileRejectsStaleBaselineQuotaAndTightensToNewActual() {
        val repo = createSyntheticRepo()
        writeKotlinLines(repo, "app/src/main/kotlin/Large.kt", 800)
        val baselineFile = writeBaseline(
            repo,
            BaselineKind.FILE_LINE_COUNT,
            """
            # Header
            app/src/main/kotlin/Large.kt=1000
            """.trimIndent() + "\n",
        )

        val preview = HygieneBaselineTightener.preview(repo, BaselineKind.FILE_LINE_COUNT)
        assertTrue("Stale higher baseline must fail strict guard", preview.report.hasBlockingIssues)
        assertTrue(preview.canApply)
        assertTrue(preview.hasChanges)
        assertEquals(1, preview.report.tightenable.size)
        val diff = preview.report.tightenable.single()
        assertEquals("app/src/main/kotlin/Large.kt", diff.key)
        assertEquals(1000, diff.oldValue)
        assertEquals(800, diff.newValue)
        assertEquals(BaselineAction.TIGHTEN_VALUE, diff.action)

        // Preview must remain strictly read-only.
        assertTrue(baselineFile.readText().contains("Large.kt=1000"))

        val applied = HygieneBaselineTightener.tightenAll(
            repoRoot = repo,
            kinds = listOf(BaselineKind.FILE_LINE_COUNT),
            apply = true,
        ).single()
        assertEquals(TightenStatus.APPLIED, applied.status)
        assertTrue(applied.changed)
        assertEquals("# Header\napp/src/main/kotlin/Large.kt=800\n", baselineFile.readText())

        val afterPreview = HygieneBaselineTightener.preview(repo, BaselineKind.FILE_LINE_COUNT)
        assertFalse(afterPreview.report.hasBlockingIssues)
    }

    // --- Row 3: Old 800 -> 490, old params 16 -> 15, or deleted target ---

    @Test
    fun targetsReturningWithinLimitOrDeletedAreReportedObsoleteAndRemovedByTightener() {
        val repo = createSyntheticRepo()
        writeKotlinLines(repo, "app/src/main/kotlin/Shrunk.kt", 490)
        writeFile(
            repo,
            "app/src/main/kotlin/CleanedComposable.kt",
            composableSource("CleanedScreen", 15),
        )

        val lineBaseline = writeBaseline(
            repo,
            BaselineKind.FILE_LINE_COUNT,
            """
            # Line header
            app/src/main/kotlin/Shrunk.kt=800
            app/src/main/kotlin/DeletedFile.kt=750
            """.trimIndent() + "\n",
        )
        val compBaseline = writeBaseline(
            repo,
            BaselineKind.COMPOSABLE_PARAM_COUNT,
            """
            # Composable header
            app/src/main/kotlin/CleanedComposable.kt::CleanedScreen=16
            app/src/main/kotlin/DeletedComposable.kt::GoneScreen=22
            """.trimIndent() + "\n",
        )

        val previews = HygieneBaselineTightener.previewAll(
            repoRoot = repo,
            kinds = listOf(BaselineKind.FILE_LINE_COUNT, BaselineKind.COMPOSABLE_PARAM_COUNT),
        )
        assertEquals(2, previews[0].report.obsolete.size)
        assertEquals(490, previews[0].report.obsolete[0].newValue)
        assertEquals(0, previews[0].report.obsolete[1].newValue)
        assertEquals(2, previews[1].report.obsolete.size)
        assertEquals(15, previews[1].report.obsolete[0].newValue)
        assertEquals(0, previews[1].report.obsolete[1].newValue)

        val outcomes = HygieneBaselineTightener.tightenAll(
            repoRoot = repo,
            kinds = listOf(BaselineKind.FILE_LINE_COUNT, BaselineKind.COMPOSABLE_PARAM_COUNT),
            apply = true,
        )
        assertTrue(outcomes.all { it.status == TightenStatus.APPLIED && it.changed })
        assertEquals("# Line header\n", lineBaseline.readText())
        assertEquals("# Composable header\n", compBaseline.readText())
    }

    // --- Row 4: Old 800 -> 810, new Suppress, zero-baseline new entries ---

    @Test
    fun regressionsAndZeroBaselineAdditionsFailAndTightenerRefusesWrite() {
        val repo = createSyntheticRepo()
        writeKotlinLines(repo, "app/src/main/kotlin/Grown.kt", 810)
        writeFile(
            repo,
            "app/src/main/kotlin/NewSuppress.kt",
            """
            package demo
            @Suppress("UNUSED_VARIABLE")
            fun sample() {
                val x = 1
            }
            """.trimIndent() + "\n",
        )
        writeFile(
            repo,
            "app/src/main/kotlin/NewCoroutineAndGhostDoc.kt",
            """
            package demo
            // See MISSING_SPEC_DOC.md for details.
            suspend fun work() {
                runCatching { Unit }
            }
            """.trimIndent() + "\n",
        )

        val origLine = "# Line\napp/src/main/kotlin/Grown.kt=800\n"
        val origSup = "# Suppress\n"
        val origCoro = "# Coroutine\n"
        val origGhost = "# Ghost\n"
        val lineFile = writeBaseline(repo, BaselineKind.FILE_LINE_COUNT, origLine)
        val supFile = writeBaseline(repo, BaselineKind.DEAD_CODE_SUPPRESS, origSup)
        val coroFile = writeBaseline(repo, BaselineKind.COROUTINE_CANCELLATION, origCoro)
        val ghostFile = writeBaseline(repo, BaselineKind.GHOST_DOC_REFS, origGhost)

        val outcomes = HygieneBaselineTightener.tightenAll(
            repoRoot = repo,
            kinds = listOf(
                BaselineKind.FILE_LINE_COUNT,
                BaselineKind.DEAD_CODE_SUPPRESS,
                BaselineKind.COROUTINE_CANCELLATION,
                BaselineKind.GHOST_DOC_REFS,
            ),
            apply = true,
        )

        assertTrue(outcomes.all { it.status == TightenStatus.REFUSED && !it.changed })
        assertEquals(1, outcomes[0].report.increased.size)
        assertEquals(1, outcomes[1].report.added.size)
        assertEquals(1, outcomes[2].report.added.size)
        assertEquals(1, outcomes[3].report.added.size)

        // All baseline files must remain untouched on disk.
        assertEquals(origLine, lineFile.readText())
        assertEquals(origSup, supFile.readText())
        assertEquals(origCoro, coroFile.readText())
        assertEquals(origGhost, ghostFile.readText())
    }

    // --- Row 5: One grows, another shrinks, same total -> grown item still fails ---

    @Test
    fun equalTotalTradeOffStillFailsOnGrownItemAndRefusesTighten() {
        val repo = createSyntheticRepo()
        writeKotlinLines(repo, "app/src/main/kotlin/FileA.kt", 810)
        writeKotlinLines(repo, "app/src/main/kotlin/FileB.kt", 790)
        val original = """
            # Total = 1600 before and after
            app/src/main/kotlin/FileA.kt=800
            app/src/main/kotlin/FileB.kt=800
        """.trimIndent() + "\n"
        val lineFile = writeBaseline(repo, BaselineKind.FILE_LINE_COUNT, original)

        val outcome = HygieneBaselineTightener.tightenAll(
            repoRoot = repo,
            kinds = listOf(BaselineKind.FILE_LINE_COUNT),
            apply = true,
        ).single()

        assertEquals(TightenStatus.REFUSED, outcome.status)
        assertFalse(outcome.changed)
        assertEquals(1, outcome.report.increased.size)
        assertEquals("app/src/main/kotlin/FileA.kt", outcome.report.increased.single().key)
        assertEquals(1, outcome.report.tightenable.size)
        assertEquals("app/src/main/kotlin/FileB.kt", outcome.report.tightenable.single().key)
        assertEquals(original, lineFile.readText())
    }

    // --- Row 6: File rename, #N overload ordinal-drift proof, reorder, same-name delete ---

    @Test
    fun legacyOverLimitNumberingDemonstratesSilentQuotaInheritanceBugAndNewEngineBlocksIt() {
        val relPath = "app/src/main/kotlin/Card.kt"
        val baselineText = """
            # Legacy multi-overload baseline
            $relPath::Card=25
            $relPath::Card#2=18
        """.trimIndent() + "\n"

        // First overload drops from 25 -> 12 (<=15), while second overload regresses from 18 -> 23.
        val sourceAfterPartialDrop = """
            package demo
            import androidx.compose.runtime.Composable
            ${composableFunctionBody("Card", 12)}
            ${composableFunctionBody("Card", 23)}
        """.trimIndent() + "\n"

        val parsedComposables = KotlinHygieneScanner.parseComposableFunctions(
            relPath,
            KotlinHygieneScanner.stripCommentsAndStrings(sourceAfterPartialDrop),
        )
        val parsedBaseline = HygieneBaselineParser.parseIntBaseline(
            baselineText,
            "composable-param-count-baseline.txt",
            BaselineKind.COMPOSABLE_PARAM_COUNT,
        )

        // Proof of legacy bug: filtering (>15) before ordinal numbering re-indexes #2 to #1,
        // letting the regressed 23-param overload silently inherit the 25-param quota.
        val legacyViolations = mutableListOf<String>()
        val overLimitOnly = parsedComposables.filter { it.paramCount > 15 }
        val seen = mutableMapOf<String, Int>()
        for (info in overLimitOnly) {
            val occ = (seen[info.functionName] ?: 0) + 1
            seen[info.functionName] = occ
            val legacyKey = if (occ == 1) "${info.relativePath}::${info.functionName}" else "${info.relativePath}::${info.functionName}#$occ"
            val limit = parsedBaseline.entries[legacyKey] ?: 15
            if (info.paramCount > limit) {
                legacyViolations += legacyKey
            }
        }
        assertTrue("Legacy filter-then-number logic silently missed 18->23 regression", legacyViolations.isEmpty())

        // New conservative engine rejects silent quota transfer and reports manual review.
        val report = HygieneBaselineComparator.compareComposableBaseline(
            allComposables = parsedComposables,
            parsedBaseline = parsedBaseline,
        )
        assertTrue(report.hasBlockingIssues)
        assertFalse(report.canAutoTighten)
        assertEquals(1, report.increased.size)
        assertEquals(18, report.increased.single().oldValue)
        assertEquals(23, report.increased.single().newValue)
        assertEquals(setOf("$relPath::Card", "$relPath::Card#2"), report.manualReview.map { it.key }.toSet())
    }

    @Test
    fun fileRenameOverloadReorderAndSameNameDeletionNeverTransferQuotaSilently() {
        // 1. File rename: OldScreen.kt (800) renamed to NewScreen.kt (800)
        val renameBaseline = HygieneBaselineParser.parseIntBaseline(
            "app/src/main/kotlin/OldScreen.kt=800\n",
            "file-line-count-baseline.txt",
            BaselineKind.FILE_LINE_COUNT,
        )
        val renameReport = HygieneBaselineComparator.compareBaseline(
            kind = BaselineKind.FILE_LINE_COUNT,
            actualValues = mapOf("app/src/main/kotlin/NewScreen.kt" to 800),
            parsedBaseline = renameBaseline,
        )
        assertTrue(renameReport.hasBlockingIssues)
        assertFalse(renameReport.canAutoTighten)
        assertEquals(listOf("app/src/main/kotlin/NewScreen.kt"), renameReport.added.map { it.key })
        assertEquals(listOf("app/src/main/kotlin/OldScreen.kt"), renameReport.obsolete.map { it.key })
        assertTrue(renameReport.manualReview.any { "OldScreen.kt" in it.key && "NewScreen.kt" in it.key })

        // 2. Overload reorder: [25, 18] swapped to [18, 25]
        val relPath = "app/src/main/kotlin/Overloads.kt"
        val overloadBaseline = HygieneBaselineParser.parseIntBaseline(
            "$relPath::Badge=25\n$relPath::Badge#2=18\n",
            "composable-param-count-baseline.txt",
            BaselineKind.COMPOSABLE_PARAM_COUNT,
        )
        val reorderReport = HygieneBaselineComparator.compareComposableBaseline(
            allComposables = listOf(
                ComposableParamInfo(relPath, "Badge", 10, 18),
                ComposableParamInfo(relPath, "Badge", 40, 25),
            ),
            parsedBaseline = overloadBaseline,
        )
        assertTrue(reorderReport.hasBlockingIssues)
        assertFalse(reorderReport.canAutoTighten)
        assertEquals(1, reorderReport.increased.size)
        assertEquals(setOf("$relPath::Badge", "$relPath::Badge#2"), reorderReport.manualReview.map { it.key }.toSet())

        // 3. Same-name overload deletion: delete Badge(25) leaving [18], or delete Badge(18) leaving [25]
        val deleteFirstReport = HygieneBaselineComparator.compareComposableBaseline(
            allComposables = listOf(
                ComposableParamInfo(relPath, "Badge", 40, 18),
            ),
            parsedBaseline = overloadBaseline,
        )
        assertTrue(deleteFirstReport.hasBlockingIssues)
        assertFalse(deleteFirstReport.canAutoTighten)
        assertEquals(setOf("$relPath::Badge", "$relPath::Badge#2"), deleteFirstReport.manualReview.map { it.key }.toSet())

        val deleteSecondReport = HygieneBaselineComparator.compareComposableBaseline(
            allComposables = listOf(
                ComposableParamInfo(relPath, "Badge", 10, 25),
            ),
            parsedBaseline = overloadBaseline,
        )
        assertTrue(deleteSecondReport.hasBlockingIssues)
        assertFalse(deleteSecondReport.canAutoTighten)
        assertEquals(1, deleteSecondReport.increased.size)
        assertEquals(setOf("$relPath::Badge", "$relPath::Badge#2"), deleteSecondReport.manualReview.map { it.key }.toSet())

        // 4. Both overloads drop <= 15 -> cleanly obsolete with zero risk of quota inheritance
        val bothCleanedReport = HygieneBaselineComparator.compareComposableBaseline(
            allComposables = listOf(
                ComposableParamInfo(relPath, "Badge", 10, 12),
                ComposableParamInfo(relPath, "Badge", 40, 14),
            ),
            parsedBaseline = overloadBaseline,
        )
        assertTrue(bothCleanedReport.canAutoTighten)
        assertTrue(bothCleanedReport.manualReview.isEmpty())
        assertEquals(setOf("$relPath::Badge", "$relPath::Badge#2"), bothCleanedReport.obsolete.map { it.key }.toSet())
    }

    // --- Row 7: Empty baseline, comments, blank lines, Chinese/Unicode path, CRLF/LF idempotency ---

    @Test
    fun emptyBaselineCommentsBlankLinesUnicodePathsAndLineEndingsAreStableAndIdempotent() {
        val repoCrlf = createSyntheticRepo("repo-crlf")
        val repoLf = createSyntheticRepo("repo-lf")
        val unicodePath = "app/src/main/kotlin/中文模块/播放列表页面.kt"
        writeKotlinLines(repoCrlf, unicodePath, 550)
        writeKotlinLines(repoLf, unicodePath, 550)

        val crlfContent = "# 中文注释头\r\n\r\n$unicodePath=600\r\n# 保留尾部注释\r\n"
        val lfContent = crlfContent.replace("\r\n", "\n")

        val crlfBaseline = writeBaseline(repoCrlf, BaselineKind.FILE_LINE_COUNT, crlfContent)
        val lfBaseline = writeBaseline(repoLf, BaselineKind.FILE_LINE_COUNT, lfContent)

        val firstCrlf = HygieneBaselineTightener.tightenAll(
            repoRoot = repoCrlf,
            kinds = listOf(BaselineKind.FILE_LINE_COUNT),
            apply = true,
        ).single()
        val firstLf = HygieneBaselineTightener.tightenAll(
            repoRoot = repoLf,
            kinds = listOf(BaselineKind.FILE_LINE_COUNT),
            apply = true,
        ).single()

        assertEquals(TightenStatus.APPLIED, firstCrlf.status)
        assertEquals(TightenStatus.APPLIED, firstLf.status)
        val expectedCanonical = "# 中文注释头\n\n$unicodePath=550\n# 保留尾部注释\n"
        assertEquals(expectedCanonical, crlfBaseline.readText())
        assertEquals(expectedCanonical, lfBaseline.readText())

        // Second run must be a strict no-op with identical bytes.
        val secondCrlf = HygieneBaselineTightener.tightenAll(
            repoRoot = repoCrlf,
            kinds = listOf(BaselineKind.FILE_LINE_COUNT),
            apply = true,
        ).single()
        assertEquals(TightenStatus.NO_CHANGES, secondCrlf.status)
        assertFalse(secondCrlf.changed)
        assertEquals(expectedCanonical, crlfBaseline.readText())

        // Empty baseline (0 bytes) parses cleanly with zero errors.
        val parsedEmpty = HygieneBaselineParser.parseIntBaseline("", "empty.txt", BaselineKind.COROUTINE_CANCELLATION)
        assertTrue(parsedEmpty.isValid)
        assertTrue(parsedEmpty.entries.isEmpty())

        // Valid Unicode path with #N overload suffix parses cleanly.
        val unicodeComposableBaseline = HygieneBaselineParser.parseIntBaseline(
            "# Unicode overload\r\n$unicodePath::中文组件=20\r\n$unicodePath::中文组件#2=18\r\n",
            "composable-param-count-baseline.txt",
            BaselineKind.COMPOSABLE_PARAM_COUNT,
        )
        assertTrue(unicodeComposableBaseline.isValid)
        assertEquals(20, unicodeComposableBaseline.entries["$unicodePath::中文组件"])
        assertEquals(18, unicodeComposableBaseline.entries["$unicodePath::中文组件#2"])
    }

    @Test
    fun collectorPreservesProductionScopeAndIgnoresTestAndThirdPartyFiles() {
        val repo = createSyntheticRepo("scope-check", includeCoreStub = false)
        writeKotlinLines(repo, "app/src/main/kotlin/AppProd.kt", 120)
        writeKotlinLines(repo, "core/common/src/main/kotlin/CoreProd.kt", 130)
        writeKotlinLines(repo, "app/src/test/kotlin/HugeTest.kt", 900)
        writeKotlinLines(repo, "app/src/androidTest/kotlin/HugeAndroidTest.kt", 900)
        writeKotlinLines(repo, "third-party/lib/src/main/kotlin/ThirdParty.kt", 900)

        val collected = HygieneMetricCollector.collect(repo, BaselineKind.FILE_LINE_COUNT)
        assertTrue(collected.scanErrors.isEmpty())
        assertEquals(
            setOf(
                "app/src/main/kotlin/AppProd.kt",
                "core/common/src/main/kotlin/CoreProd.kt",
            ),
            collected.values.keys,
        )
    }

    // --- Row 8: Forged missing/partial source roots & simulated scan/baseline I/O exceptions ---

    @Test
    fun missingSourceRootsAndScanExceptionsFailClosedWithoutWipingBaseline() {
        val originalBaseline = "# Protected baseline\napp/src/main/kotlin/Important.kt=900\n"

        // Case 1: Missing app/src/main
        val missingAppMainRepo = tempFolder.newFolder("missing-app-main")
        File(missingAppMainRepo, "core").mkdirs()
        val missingAppBaseline = writeBaseline(missingAppMainRepo, BaselineKind.FILE_LINE_COUNT, originalBaseline)
        val missingAppOutcome = HygieneBaselineTightener.tightenAll(
            repoRoot = missingAppMainRepo,
            kinds = listOf(BaselineKind.FILE_LINE_COUNT),
            apply = true,
        ).single()
        assertEquals(TightenStatus.REFUSED, missingAppOutcome.status)
        assertTrue(missingAppOutcome.report.scanErrors.isNotEmpty())
        assertTrue("Must not treat missing scan root as obsolete deletions", missingAppOutcome.report.obsolete.isEmpty())
        assertEquals(originalBaseline, missingAppBaseline.readText())

        // Case 2: Missing core directory
        val missingCoreRepo = tempFolder.newFolder("missing-core")
        writeKotlinLines(missingCoreRepo, "app/src/main/kotlin/Important.kt", 900)
        val missingCoreBaseline = writeBaseline(missingCoreRepo, BaselineKind.FILE_LINE_COUNT, originalBaseline)
        val missingCoreOutcome = HygieneBaselineTightener.tightenAll(
            repoRoot = missingCoreRepo,
            kinds = listOf(BaselineKind.FILE_LINE_COUNT),
            apply = true,
        ).single()
        assertEquals(TightenStatus.REFUSED, missingCoreOutcome.status)
        assertTrue(missingCoreOutcome.report.scanErrors.isNotEmpty())
        assertEquals(originalBaseline, missingCoreBaseline.readText())

        // Case 3: Missing repository root completely
        val missingRoot = File(tempFolder.root, "does-not-exist-repo")
        val missingRootPreview = HygieneBaselineTightener.preview(
            repoRoot = missingRoot,
            kind = BaselineKind.FILE_LINE_COUNT,
            baselineFile = missingAppBaseline,
        )
        assertFalse(missingRootPreview.canApply)
        assertNull(missingRootPreview.renderedContent)
        assertTrue(missingRootPreview.report.scanErrors.isNotEmpty())

        // Case 4: Simulated mid-scan source I/O exception
        val ioFailRepo = createSyntheticRepo("io-fail")
        writeKotlinLines(ioFailRepo, "app/src/main/kotlin/Important.kt", 600)
        val ioFailBaseline = writeBaseline(ioFailRepo, BaselineKind.FILE_LINE_COUNT, originalBaseline)
        val ioFailOutcome = HygieneBaselineTightener.tightenAll(
            repoRoot = ioFailRepo,
            kinds = listOf(BaselineKind.FILE_LINE_COUNT),
            apply = true,
            fileReader = { throw IOException("Simulated disk read error") },
        ).single()
        assertEquals(TightenStatus.REFUSED, ioFailOutcome.status)
        assertFalse(ioFailOutcome.changed)
        assertTrue(ioFailOutcome.report.scanErrors.isNotEmpty())
        assertTrue(ioFailOutcome.report.obsolete.isEmpty())
        assertEquals(originalBaseline, ioFailBaseline.readText())

        // Case 5: Simulated baseline file read I/O exception fails closed without crashing
        val unreadableBaselineOutcome = HygieneBaselineTightener.tightenAll(
            repoRoot = ioFailRepo,
            kinds = listOf(BaselineKind.FILE_LINE_COUNT),
            apply = true,
            baselineReader = { throw IOException("Simulated baseline read error") },
        ).single()
        assertEquals(TightenStatus.REFUSED, unreadableBaselineOutcome.status)
        assertFalse(unreadableBaselineOutcome.changed)
        assertTrue(unreadableBaselineOutcome.report.scanErrors.any { "Failed to read baseline file" in it.reason })
        assertEquals(originalBaseline, ioFailBaseline.readText())
    }

    @Test
    fun partialEmptySourceRootRefusesTighteningWithoutDeletingOtherHalf() {
        val originalBaseline = """
            # Both halves present in baseline
            app/src/main/kotlin/ImportantApp.kt=900
            core/common/src/main/kotlin/ImportantCore.kt=850
        """.trimIndent() + "\n"

        // Case A: app/src/main directory exists but has 0 .kt files, while core/ has .kt files
        val emptyAppHalfRepo = createSyntheticRepo("empty-app-half", includeCoreStub = false)
        writeKotlinLines(emptyAppHalfRepo, "core/common/src/main/kotlin/ImportantCore.kt", 850)
        val emptyAppBaseline = writeBaseline(emptyAppHalfRepo, BaselineKind.FILE_LINE_COUNT, originalBaseline)

        val emptyAppOutcome = HygieneBaselineTightener.tightenAll(
            repoRoot = emptyAppHalfRepo,
            kinds = listOf(BaselineKind.FILE_LINE_COUNT),
            apply = true,
        ).single()
        assertEquals(TightenStatus.REFUSED, emptyAppOutcome.status)
        assertFalse(emptyAppOutcome.changed)
        assertTrue(emptyAppOutcome.report.scanErrors.any { it.path == "app/src/main" })
        assertTrue(emptyAppOutcome.report.obsolete.isEmpty())
        assertEquals(originalBaseline, emptyAppBaseline.readText())

        // Case B: core/ directory exists with empty src/main (0 .kt files), while app/src/main has .kt files
        val emptyCoreHalfRepo = createSyntheticRepo("empty-core-half", includeCoreStub = false)
        writeKotlinLines(emptyCoreHalfRepo, "app/src/main/kotlin/ImportantApp.kt", 900)
        val emptyCoreBaseline = writeBaseline(emptyCoreHalfRepo, BaselineKind.FILE_LINE_COUNT, originalBaseline)

        val emptyCoreOutcome = HygieneBaselineTightener.tightenAll(
            repoRoot = emptyCoreHalfRepo,
            kinds = listOf(BaselineKind.FILE_LINE_COUNT),
            apply = true,
        ).single()
        assertEquals(TightenStatus.REFUSED, emptyCoreOutcome.status)
        assertFalse(emptyCoreOutcome.changed)
        assertTrue(emptyCoreOutcome.report.scanErrors.any { it.path == "core" })
        assertTrue(emptyCoreOutcome.report.obsolete.isEmpty())
        assertEquals(originalBaseline, emptyCoreBaseline.readText())
    }

    // --- Read-only real-repo preview verification across all 5 baselines ---

    @Test
    fun realRepositoryReadOnlyPreviewReportsZeroDriftAcrossAllFiveBaselines() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val beforeSnapshots = BaselineKind.entries.associateWith { it.baselineFile(repoRoot).readText() }

        val previews = HygieneBaselineTightener.previewAll(repoRoot = repoRoot)
        assertEquals(BaselineKind.entries.size, previews.size)

        for (preview in previews) {
            assertTrue("Expected clean real-repo baseline: ${preview.formatPreview()}", preview.canApply)
            assertFalse("Expected zero blocking issues: ${preview.formatPreview()}", preview.report.hasBlockingIssues)
            assertFalse("Expected zero drift: ${preview.formatPreview()}", preview.hasChanges)
        }

        // Verify previewAll performed zero disk mutations.
        for ((kind, beforeText) in beforeSnapshots) {
            assertEquals(beforeText, kind.baselineFile(repoRoot).readText())
        }
    }

    private fun createSyntheticRepo(
        name: String = "repo-${System.nanoTime()}",
        includeCoreStub: Boolean = true,
    ): File {
        val root = tempFolder.newFolder(name)
        File(root, "app/src/main/kotlin").mkdirs()
        File(root, "core/common/src/main/kotlin").mkdirs()
        File(root, "app/src/test/resources/hygiene").mkdirs()
        if (includeCoreStub) {
            writeFile(root, "core/common/src/main/kotlin/CoreStub.kt", "package demo\ninternal object CoreStub\n")
        }
        return root
    }

    private fun writeFile(repoRoot: File, relPath: String, content: String): File {
        val file = File(repoRoot, relPath)
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
        return file
    }

    private fun writeKotlinLines(repoRoot: File, relPath: String, lineCount: Int): File {
        val lines = mutableListOf("package demo")
        while (lines.size < lineCount) {
            lines += "private val line_${lines.size} = ${lines.size}"
        }
        return writeFile(repoRoot, relPath, lines.joinToString("\n") + "\n")
    }

    private fun writeBaseline(repoRoot: File, kind: BaselineKind, content: String): File {
        val file = kind.baselineFile(repoRoot)
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
        return file
    }

    private fun composableSource(name: String, paramCount: Int): String =
        "package demo\nimport androidx.compose.runtime.Composable\n" + composableFunctionBody(name, paramCount) + "\n"

    private fun composableFunctionBody(name: String, paramCount: Int): String {
        val params = (1..paramCount).joinToString(", ") { "p$it: Int" }
        return "@Composable\nfun $name($params) {}"
    }
}
