package com.amplayer.navidrome.hygiene

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests and full-repository read-only smoke tests for [EffectiveLocMetric] and
 * [EffectiveLocReportGenerator].
 */
class EffectiveLocMetricTest {

    private fun assertConservationLaw(count: EffectiveLocCount) {
        val reconstructed = count.countedCodeLines +
            count.excludedPackageImportLines +
            count.excludedBlankOrCommentLines +
            count.excludedStructuralOnlyLines
        assertEquals(
            "Conservation invariant violated: $count",
            count.physicalLines,
            reconstructed,
        )
        assertTrue(count.effectiveUnits >= 0)
        assertTrue(count.semicolonPackedLines >= 0)
        assertTrue(count.extraSemicolonStatements >= count.semicolonPackedLines)
    }

    @Test
    fun emptyAndBlankOnlyFilesHaveZeroEffectiveUnits() {
        val empty = EffectiveLocMetric.measure("")
        assertEquals(0, empty.physicalLines)
        assertEquals(0, empty.effectiveUnits)
        assertConservationLaw(empty)

        val blanks = EffectiveLocMetric.measure("   \n\t\n\r\n")
        assertEquals(3, blanks.physicalLines)
        assertEquals(0, blanks.effectiveUnits)
        assertEquals(3, blanks.excludedBlankOrCommentLines)
        assertConservationLaw(blanks)
    }

    @Test
    fun crlfLfAndMissingTrailingNewlineProduceIdenticalCounts() {
        val lfNoTrailing = "package demo\n\nval a = 1\nval b = 2"
        val lfWithTrailing = "$lfNoTrailing\n"
        val crlfNoTrailing = lfNoTrailing.replace("\n", "\r\n")
        val crlfWithTrailing = "$crlfNoTrailing\r\n"
        val withBom = "\uFEFF$lfWithTrailing"

        val base = EffectiveLocMetric.measure(lfNoTrailing)
        assertEquals(4, base.physicalLines)
        assertEquals(2, base.effectiveUnits)
        assertEquals(1, base.excludedPackageImportLines)
        assertEquals(1, base.excludedBlankOrCommentLines)
        assertConservationLaw(base)

        assertEquals(base, EffectiveLocMetric.measure(lfWithTrailing))
        assertEquals(base, EffectiveLocMetric.measure(crlfNoTrailing))
        assertEquals(base, EffectiveLocMetric.measure(crlfWithTrailing))
        assertEquals(base, EffectiveLocMetric.measure(withBom))
    }

    @Test
    fun nestedBlockCommentsAndKDocAreExcludedEvenWithSemicolons() {
        val source = """
            /**
             * KDoc with semicolons; a = 1; b = 2;
             * More documentation.
             */
            /* outer comment /* nested; inner; comment */ still outer; */
            val a = 1 /* inline; comment */
            val b = /* inline /* nested; */ comment */ 2 // trailing; comment
            /* multi-line
               still comment;
               end */ val c = 3
        """.trimIndent()

        val count = EffectiveLocMetric.measure(source)
        assertEquals(3, count.effectiveUnits)
        assertEquals(0, count.semicolonPackedLines)
        assertEquals(0, count.extraSemicolonStatements)
        assertConservationLaw(count)
    }

    @Test
    fun charLiteralsAndEscapedStringsIgnoreEmbeddedSemicolons() {
        val source = """
            val semiChar = ';'
            val escapedQuoteChar = '\''; val afterChar = 1
            val escapedString = "\";"
            val escapedBackslashThenSemi = "\\"; val afterString = 2
            val argList = listOf(
                ';',
                "\";",
            )
        """.trimIndent()

        val count = EffectiveLocMetric.measure(source)
        // Lines:
        // 1: val semiChar = ';' -> 1
        // 2: val escapedQuoteChar = '\''; val afterChar = 1 -> 2 (+1 extra)
        // 3: val escapedString = "\";" -> 1
        // 4: val escapedBackslashThenSemi = "\\"; val afterString = 2 -> 2 (+1 extra)
        // 5: val argList = listOf( -> 1
        // 6: ';', -> 1
        // 7: "\";", -> 1
        // 8: ) -> 0 (structural closing-only)
        assertEquals(9, count.effectiveUnits)
        assertEquals(2, count.semicolonPackedLines)
        assertEquals(2, count.extraSemicolonStatements)
        assertEquals(1, count.excludedStructuralOnlyLines)
        assertConservationLaw(count)

        val expanded = EffectiveLocMetric.expandSemicolonPackedStatements(source)
        val expandedCount = EffectiveLocMetric.measure(expanded)
        assertEquals(count.effectiveUnits, expandedCount.effectiveUnits)
        assertEquals(0, expandedCount.semicolonPackedLines)
        assertEquals(0, expandedCount.extraSemicolonStatements)
        assertEquals(count.physicalLines + count.extraSemicolonStatements, expandedCount.physicalLines)
    }

    @Test
    fun tripleQuotedRawStringsIgnoreEmbeddedSemicolonsAndHandleMultilineAndExtraQuotes() {
        val source = """
            val shader = ${"\"\"\""}
                uniform float a;
                uniform float b;

                return a + b;
            ${"\"\"\""}.trimIndent()
            val quoted = ${"\"\"\""}hello; "world";${"\"\"\"\""}
            val closedAlone = ${"\"\"\""}
                SELECT 1; SELECT 2;
            ${"\"\"\""}
        """.trimIndent()

        val count = EffectiveLocMetric.measure(source)
        // shader: open(1) + uniform a(1) + uniform b(1) + blank(0) + return(1) + .trimIndent()(1) = 5
        // quoted: 1
        // closedAlone: open(1) + SELECT(1) + closing-only """(0) = 2
        assertEquals(8, count.effectiveUnits)
        assertEquals(0, count.semicolonPackedLines)
        assertEquals(0, count.extraSemicolonStatements)
        assertConservationLaw(count)
    }

    @Test
    fun stringTemplatesLexEmbeddedKotlinExpressionsAndNestedStringsAccurately() {
        val packedTemplate = """val s = "${'$'}{a; b}""""
        val packedCount = EffectiveLocMetric.measure(packedTemplate)
        assertEquals(2, packedCount.effectiveUnits)
        assertEquals(1, packedCount.semicolonPackedLines)
        assertEquals(1, packedCount.extraSemicolonStatements)
        assertConservationLaw(packedCount)

        val packedExpanded = EffectiveLocMetric.expandSemicolonPackedStatements(packedTemplate)
        val packedExpandedCount = EffectiveLocMetric.measure(packedExpanded)
        assertEquals(packedCount.effectiveUnits, packedExpandedCount.effectiveUnits)
        assertEquals(0, packedExpandedCount.extraSemicolonStatements)

        val blockTemplate = """val s = "${'$'}{run { a = 1; b = 2 }}""""
        val blockCount = EffectiveLocMetric.measure(blockTemplate)
        assertEquals(2, blockCount.effectiveUnits)
        assertEquals(1, blockCount.semicolonPackedLines)
        assertEquals(1, blockCount.extraSemicolonStatements)

        val nestedStringInTemplate = """val s = "${'$'}{foo("a; b")}""""
        val nestedStringCount = EffectiveLocMetric.measure(nestedStringInTemplate)
        assertEquals(1, nestedStringCount.effectiveUnits)
        assertEquals(0, nestedStringCount.semicolonPackedLines)
        assertEquals(0, nestedStringCount.extraSemicolonStatements)

        val semiAfterNestedStringTemplate = """val s = "${'$'}{foo("a")}"; bar()"""
        val afterTemplateCount = EffectiveLocMetric.measure(semiAfterNestedStringTemplate)
        assertEquals(2, afterTemplateCount.effectiveUnits)
        assertEquals(1, afterTemplateCount.semicolonPackedLines)
        assertEquals(1, afterTemplateCount.extraSemicolonStatements)

        val escapedDollarTemplate = """val s = "\${'$'}{a; b}""""
        val escapedDollarCount = EffectiveLocMetric.measure(escapedDollarTemplate)
        assertEquals(1, escapedDollarCount.effectiveUnits)
        assertEquals(0, escapedDollarCount.semicolonPackedLines)
        assertEquals(0, escapedDollarCount.extraSemicolonStatements)
    }

    @Test
    fun singleLineMultiStatementStrictlyEqualsMultiLineExpansion() {
        val packedTwo = "a = 1; b = 2"
        val expandedTwo = "a = 1\nb = 2"

        val packedTwoCount = EffectiveLocMetric.measure(packedTwo)
        val expandedTwoCount = EffectiveLocMetric.measure(expandedTwo)
        assertEquals(2, packedTwoCount.effectiveUnits)
        assertEquals(1, packedTwoCount.semicolonPackedLines)
        assertEquals(1, packedTwoCount.extraSemicolonStatements)
        assertEquals(expandedTwoCount.effectiveUnits, packedTwoCount.effectiveUnits)
        assertEquals(0, expandedTwoCount.semicolonPackedLines)
        assertEquals(0, expandedTwoCount.extraSemicolonStatements)

        val packedBlock = """
            fun update() {
                if (ready) { a = 1; b = 2; c = 3 }
                x = 10; y = 20
            }
        """.trimIndent()
        val expandedBlock = """
            fun update() {
                if (ready) {
                    a = 1
                    b = 2
                    c = 3
                }
                x = 10
                y = 20
            }
        """.trimIndent()

        val packedBlockCount = EffectiveLocMetric.measure(packedBlock)
        val expandedBlockCount = EffectiveLocMetric.measure(expandedBlock)
        // Note: `if (ready) { a = 1; b = 2; c = 3 }` has 3 segments on line 2 vs `if (ready) {` + 3 lines = 4;
        // verify direct lexical expansion of `packedBlock` preserves effectiveUnits identically.
        val lexicallyExpanded = EffectiveLocMetric.expandSemicolonPackedStatements(packedBlock)
        val lexicallyExpandedCount = EffectiveLocMetric.measure(lexicallyExpanded)
        assertEquals(packedBlockCount.effectiveUnits, lexicallyExpandedCount.effectiveUnits)
        assertEquals(0, lexicallyExpandedCount.semicolonPackedLines)
        assertEquals(0, lexicallyExpandedCount.extraSemicolonStatements)
        assertEquals(
            packedBlockCount.physicalLines + packedBlockCount.extraSemicolonStatements,
            lexicallyExpandedCount.physicalLines,
        )
        assertTrue(expandedBlockCount.effectiveUnits >= packedBlockCount.effectiveUnits)
        assertConservationLaw(packedBlockCount)
        assertConservationLaw(expandedBlockCount)
    }

    @Test
    fun redundantTrailingAndEnumSemicolonsDoNotInflateEffectiveUnits() {
        val source = """
            val x = 1;
            val y = 2; // trailing comment
            val z = 3;;
            if (x > 0) { run(); }

            enum class StandaloneSemi {
                ALPHA,
                BETA,
                ;

                fun label(): String = name
            }

            enum class TrailingSemi {
                ONE,
                TWO;
                fun value(): Int = ordinal
            }

            enum class SingleLineEnum { A, B; }
        """.trimIndent()

        val count = EffectiveLocMetric.measure(source)
        assertEquals(0, count.semicolonPackedLines)
        assertEquals(0, count.extraSemicolonStatements)
        // 4 top statements + StandaloneSemi(enum, ALPHA, BETA, fun = 4) +
        // TrailingSemi(enum, ONE, TWO, fun = 4) + SingleLineEnum(1) = 13
        assertEquals(13, count.effectiveUnits)
        assertConservationLaw(count)

        val packedEnum = EffectiveLocMetric.measure("enum class Packed { A, B; fun label() = name }")
        assertEquals(2, packedEnum.effectiveUnits)
        assertEquals(1, packedEnum.semicolonPackedLines)
        assertEquals(1, packedEnum.extraSemicolonStatements)
        assertConservationLaw(packedEnum)

        val backtickIdent = EffectiveLocMetric.measure("fun `semicolon; in; name`() = 1")
        assertEquals(1, backtickIdent.effectiveUnits)
        assertEquals(0, backtickIdent.semicolonPackedLines)
        assertEquals(0, backtickIdent.extraSemicolonStatements)
        assertConservationLaw(backtickIdent)
    }

    @Test
    fun packageAndImportsIncludingAliasesAndMultilineAreExcluded() {
        val source = """
            package com.example.
                multiline.pkg

            import kotlin.math.max;
            import kotlin.collections.List as KtList
            import com.example.alpha.*
            import com.example.very.long.
                WrappedImport
            import com.example.other
                .DotLeadingImport
            import com.example.aliased
                as NextLineAlias
            import com.example.aliasedTwo as
                AliasOnNextLine
            import
                com.example.ImportKeywordAlone

            class RealCode {
                val import = 1
            }
        """.trimIndent()

        val count = EffectiveLocMetric.measure(source)
        assertEquals(2, count.effectiveUnits)
        assertEquals(15, count.excludedPackageImportLines)
        assertEquals(0, count.semicolonPackedLines)
        assertEquals(0, count.extraSemicolonStatements)
        assertConservationLaw(count)
    }

    @Test
    fun multilineChainedCallsLambdasAndParameterWrappingExcludeStructuralClosingLines() {
        val compact = """
            fun compute(
                items: List<Int>,
                threshold: Int,
            ) {
                val out = items
                    .filter { item ->
                        item > threshold
                    }
                    .map {
                        it * 2
                    }
                consume(
                    out,
                )
            }
        """.trimIndent()

        val withBlanksAndComments = """
            /**
             * Computes doubled values above threshold.
             */
            fun compute(
                // input items
                items: List<Int>,

                /* cutoff threshold */
                threshold: Int,
            ) {
                // chained transformation
                val out = items
                    .filter { item ->
                        /* keep only values above threshold */
                        item > threshold
                    }

                    .map {
                        it * 2 // double each value
                    }

                consume(
                    out,
                )
            }
        """.trimIndent()

        val compactCount = EffectiveLocMetric.measure(compact)
        val commentedCount = EffectiveLocMetric.measure(withBlanksAndComments)

        // Effective lines: fun compute(, items, threshold, val out = items, .filter {, item > threshold,
        // .map {, it * 2, consume(, out = 10; `) {`, `}`, `)` are all excluded.
        assertEquals(10, compactCount.effectiveUnits)
        assertEquals(compactCount.effectiveUnits, commentedCount.effectiveUnits)
        assertTrue(commentedCount.physicalLines > compactCount.physicalLines)
        assertEquals(0, compactCount.semicolonPackedLines)
        assertConservationLaw(compactCount)
        assertConservationLaw(commentedCount)
    }

    @Test
    fun reportGeneratorClassifiesThresholdsAndSemicolonBandAccurately() {
        // 1) Synthetic 490-line file with 20 packed lines (+20 extra statements):
        //    physicalLines = 490 (<= 500, UNRESTRICTED), effectiveUnits = 509 (> 500 & all candidates!)
        val packed490 = buildString {
            appendLine("package demo")
            repeat(20) { idx -> appendLine("val a$idx = $idx; val b$idx = ${idx + 1}") }
            repeat(469) { idx -> appendLine("val c$idx = $idx") }
        }
        // 2) Synthetic 520-line file heavy on comments & blank lines:
        //    physicalLines = 520 (> 500, RESTRICTED), effectiveUnits = 300 (<= 400 -> EXITING at all L!)
        val commentHeavy520 = buildString {
            appendLine("package demo")
            repeat(219) { idx -> appendLine("// explanatory comment line $idx") }
            repeat(300) { idx -> appendLine("val v$idx = $idx") }
        }
        // 3) Synthetic 560-line dense file:
        //    physicalLines = 560 (> 500, RESTRICTED), effectiveUnits = 559 (> 500 -> STILL_RESTRICTED at all L!)
        val dense560 = buildString {
            appendLine("package demo")
            repeat(559) { idx -> appendLine("val d$idx = $idx") }
        }
        // 4) Synthetic 100-line small file:
        //    physicalLines = 100, effectiveUnits = 99 (UNRESTRICTED at all L!)
        val small100 = buildString {
            appendLine("package demo")
            repeat(99) { idx -> appendLine("val s$idx = $idx") }
        }

        val sources = linkedMapOf(
            "app/src/main/kotlin/Packed490.kt" to packed490,
            "core/model/src/main/kotlin/CommentHeavy520.kt" to commentHeavy520,
            "core/playback/src/main/kotlin/Dense560.kt" to dense560,
            "core/source/src/main/kotlin/Small100.kt" to small100,
        )

        val report = EffectiveLocReportGenerator.generateFromSources(
            sourcesByRelativePath = sources,
            baselineEntryCount = 2,
        )

        assertEquals(4, report.scannedFileCount)
        assertEquals(2, report.currentRestrictedCount)
        assertEquals(EffectiveLocMetric.CANDIDATE_THRESHOLDS, report.candidateEvaluations.map { it.candidateThreshold })

        for (eval in report.candidateEvaluations) {
            assertEquals(listOf("app/src/main/kotlin/Packed490.kt"), eval.newlyRestricted.map { it.relativePath })
            assertEquals(listOf("core/model/src/main/kotlin/CommentHeavy520.kt"), eval.exitingRestricted.map { it.relativePath })
            assertEquals(listOf("core/playback/src/main/kotlin/Dense560.kt"), eval.stillRestricted.map { it.relativePath })
            assertEquals(1, eval.stillUnrestrictedCount)
            assertEquals(2, eval.boundaryCrossingFiles.size)
        }

        val eval500 = report.candidateEvaluations.first { it.candidateThreshold == 500 }
        val packedRecord = eval500.newlyRestricted.single()
        assertEquals(":app", packedRecord.module)
        assertEquals(490, packedRecord.physicalLines)
        assertEquals(509, packedRecord.effectiveUnits)
        assertEquals(20, packedRecord.semicolonPackedLines)
        assertEquals(20, packedRecord.extraSemicolonStatements)
        assertEquals(LocBucket.UNRESTRICTED, packedRecord.currentBucket)
        assertEquals(LocBucket.RESTRICTED, packedRecord.candidateBucket)
        assertTrue(packedRecord.deltaReason.startsWith("newly_restricted:semicolon_packing_exposed"))

        assertEquals(1, report.semicolonBandFiles.size)
        val band = report.semicolonBandFiles.single()
        assertEquals("app/src/main/kotlin/Packed490.kt", band.relativePath)
        assertEquals(490, band.physicalLinesBefore)
        assertEquals(510, band.expandedPhysicalLinesAfter)
        assertEquals(509, band.effectiveUnitsBefore)
        assertEquals(509, band.effectiveUnitsAfter)
        assertTrue(band.crossesCurrentPhysicalThresholdAfterExpansion)
        assertEquals(EffectiveLocMetric.CANDIDATE_THRESHOLDS, band.caughtAtCandidateThresholds)

        val markdown = EffectiveLocReportGenerator.renderMarkdownReport(report)
        assertTrue(markdown.contains("## Candidate Threshold Matrix"))
        assertTrue(markdown.contains("Packed490.kt"))
        assertTrue(markdown.contains("CommentHeavy520.kt"))
    }

    @Test
    fun fullRepoReadOnlySmokeTestIsDeterministicAndLeavesHygieneBaselinesUntouched() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val hygieneDir = File(repoRoot, "app/src/test/resources/hygiene")
        assertTrue("Missing hygiene resources directory", hygieneDir.isDirectory)

        val beforeBaselines = snapshotDirectoryBytes(hygieneDir)
        assertTrue("Expected hygiene baseline files", beforeBaselines.isNotEmpty())

        val productionFiles = KotlinHygieneScanner.productionKotlinFiles(repoRoot)
        assertTrue("Expected production Kotlin files", productionFiles.size > 100)

        for (file in productionFiles) {
            val count = EffectiveLocMetric.measure(file.readText())
            assertConservationLaw(count)
        }

        val firstReport = EffectiveLocReportGenerator.generate(repoRoot)
        val secondReport = EffectiveLocReportGenerator.generate(repoRoot)
        assertEquals("Dual-track report must be deterministic across repeated runs", firstReport, secondReport)

        val firstMarkdown = EffectiveLocReportGenerator.renderMarkdownReport(firstReport)
        val secondMarkdown = EffectiveLocReportGenerator.renderMarkdownReport(secondReport)
        assertEquals("Rendered Markdown report must be byte-for-byte deterministic", firstMarkdown, secondMarkdown)

        assertEquals(productionFiles.size, firstReport.scannedFileCount)
        assertEquals(
            EffectiveLocMetric.CANDIDATE_THRESHOLDS,
            firstReport.candidateEvaluations.map { it.candidateThreshold },
        )

        for (eval in firstReport.candidateEvaluations) {
            val partitionedTotal = eval.newlyRestricted.size +
                eval.exitingRestricted.size +
                eval.stillRestricted.size +
                eval.stillUnrestrictedCount
            assertEquals(
                "Threshold L=${eval.candidateThreshold} must partition all scanned files",
                firstReport.scannedFileCount,
                partitionedTotal,
            )
            assertEquals(
                eval.newlyRestricted.size + eval.exitingRestricted.size,
                eval.boundaryCrossingFiles.size,
            )
        }

        for (bandFile in firstReport.semicolonBandFiles) {
            assertTrue(bandFile.physicalLinesBefore in EffectiveLocMetric.SEMICOLON_BAND_MIN..EffectiveLocMetric.SEMICOLON_BAND_MAX)
            assertEquals(
                "Semicolon expansion must preserve effectiveUnits for ${bandFile.relativePath}",
                bandFile.effectiveUnitsBefore,
                bandFile.effectiveUnitsAfter,
            )
            assertEquals(
                "Expanded physical lines must equal before + extraSemicolonStatements for ${bandFile.relativePath}",
                bandFile.physicalLinesBefore + bandFile.extraSemicolonStatements,
                bandFile.expandedPhysicalLinesAfter,
            )
        }

        val afterBaselines = snapshotDirectoryBytes(hygieneDir)
        assertEquals("Hygiene baseline file set must not change", beforeBaselines.keys, afterBaselines.keys)
        for ((name, beforeBytes) in beforeBaselines) {
            assertArrayEquals(
                "Hygiene baseline file '$name' must remain byte-for-byte unmodified",
                beforeBytes,
                afterBaselines.getValue(name),
            )
        }

        // Concise summary is always safe to log; full markdown is written ONLY when explicitly requested.
        val summary = EffectiveLocReportGenerator.renderConciseSummary(firstReport)
        assertTrue(summary.contains("Effective LOC Dual-Track Summary"))
        println(summary)

        val reportOutPath = System.getProperty("weilox.effectiveLocReportOut")?.takeIf { it.isNotBlank() }
            ?: System.getenv("WEILOX_EFFECTIVE_LOC_REPORT_OUT")?.takeIf { it.isNotBlank() }
        if (reportOutPath != null) {
            val outFile = File(reportOutPath)
            outFile.parentFile?.mkdirs()
            outFile.writeText(firstMarkdown)
            assertFalse("Written report must not be empty", outFile.readText().isEmpty())
        }
    }

    private fun snapshotDirectoryBytes(dir: File): Map<String, ByteArray> =
        dir.listFiles()
            ?.filter { it.isFile }
            ?.sortedBy { it.name }
            ?.associate { it.name to it.readBytes() }
            .orEmpty()
}
