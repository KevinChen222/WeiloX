package com.amplayer.navidrome.hygiene

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic read-only package dependency scanner and observational report generator over
 * production Kotlin sources (`:app` and `:core:*`).
 *
 * Observational policy: full-repo analysis never enforces an arbitrary hard upper cap on directed
 * edges or bidirectional pairs; instead it verifies determinism, verifies read-only hygiene
 * stability, confirms decoupled imports, and exports a Markdown report when explicitly requested
 * via `-Dweilox.packageDepReportOut=<path>` or `WEILOX_PACKAGE_DEP_REPORT_OUT`.
 */
class PackageDependencyReportTest {

    @Test
    fun syntheticAcyclicGraphReportsZeroCyclesAndExactDirectedEdges() {
        val sources = listOf(
            SourceFixture(
                relativePath = "app/src/main/kotlin/com/example/ui/Screen.kt",
                content = """
                    package com.example.ui

                    import com.example.domain.UseCase
                    import com.example.model.Track
                    import kotlinx.coroutines.flow.Flow

                    class Screen
                """.trimIndent(),
            ),
            SourceFixture(
                relativePath = "app/src/main/kotlin/com/example/domain/UseCase.kt",
                content = """
                    package com.example.domain

                    import com.example.model.Track

                    class UseCase
                """.trimIndent(),
            ),
            SourceFixture(
                relativePath = "app/src/main/kotlin/com/example/model/Track.kt",
                content = """
                    package com.example.model

                    data class Track(val id: String)
                """.trimIndent(),
            ),
        )

        val report = PackageDependencyAnalyzer.analyzeSources(sources)
        assertEquals(3, report.scannedFileCount)
        assertEquals(
            listOf("com.example.domain", "com.example.model", "com.example.ui"),
            report.packages,
        )
        assertEquals(
            listOf(
                "com.example.domain -> com.example.model",
                "com.example.ui -> com.example.domain",
                "com.example.ui -> com.example.model",
            ),
            report.edges.map { "${it.fromPackage} -> ${it.toPackage}" },
        )
        assertTrue("Acyclic graph must have 0 bidirectional pairs", report.bidirectionalPairs.isEmpty())
        assertTrue("Acyclic graph must have 0 cyclic SCCs", report.cyclicSccs.isEmpty())
    }

    @Test
    fun syntheticBidirectionalAndTransitiveCyclesTriggerCycleDetectionCounterexamples() {
        // Direct 2-node bidirectional cycle: data <-> ui
        val bidirectionalSources = listOf(
            SourceFixture(
                relativePath = "app/src/main/kotlin/com/example/data/Store.kt",
                content = """
                    package com.example.data

                    import com.example.ui.HomeItem

                    class Store
                """.trimIndent(),
            ),
            SourceFixture(
                relativePath = "app/src/main/kotlin/com/example/ui/HomeItem.kt",
                content = """
                    package com.example.ui

                    import com.example.data.Store

                    class HomeItem
                """.trimIndent(),
            ),
        )

        val biReport = PackageDependencyAnalyzer.analyzeSources(bidirectionalSources)
        assertEquals(2, biReport.edges.size)
        assertEquals(1, biReport.bidirectionalPairs.size)
        assertEquals("com.example.data", biReport.bidirectionalPairs.single().packageA)
        assertEquals("com.example.ui", biReport.bidirectionalPairs.single().packageB)
        assertEquals(listOf(listOf("com.example.data", "com.example.ui")), biReport.cyclicSccs)
        assertFalse(
            "Counterexample: acyclic predicate must reject bidirectional cycle",
            biReport.isAcyclic,
        )

        // Transitive 3-node cycle: a -> b -> c -> a (0 direct bidirectional pairs, 1 3-node SCC)
        val transitiveSources = listOf(
            SourceFixture(
                relativePath = "app/src/main/kotlin/com/example/a/A.kt",
                content = "package com.example.a\nimport com.example.b.B\nclass A",
            ),
            SourceFixture(
                relativePath = "app/src/main/kotlin/com/example/b/B.kt",
                content = "package com.example.b\nimport com.example.c.C\nclass B",
            ),
            SourceFixture(
                relativePath = "app/src/main/kotlin/com/example/c/C.kt",
                content = "package com.example.c\nimport com.example.a.A\nclass C",
            ),
        )

        val triReport = PackageDependencyAnalyzer.analyzeSources(transitiveSources)
        assertEquals(3, triReport.edges.size)
        assertTrue("3-hop cycle has 0 direct 2-node bidirectional pairs", triReport.bidirectionalPairs.isEmpty())
        assertEquals(
            listOf(listOf("com.example.a", "com.example.b", "com.example.c")),
            triReport.cyclicSccs,
        )
        assertFalse(
            "Counterexample: acyclic predicate must reject transitive 3-node cycle",
            triReport.isAcyclic,
        )
    }

    @Test
    fun parserIgnoresCommentsStringsGeneratedResourcesAndResolvesAliasesWildcardsAndNestedTypes() {
        val sources = listOf(
            SourceFixture(
                relativePath = "app/src/main/kotlin/com/example/App.kt",
                content = """
                    package com.example
                    import com.example.feature.FeatureScreen
                    class App
                """.trimIndent(),
            ),
            SourceFixture(
                relativePath = "app/src/main/kotlin/com/example/feature/FeatureScreen.kt",
                content = """
                    package com.example.feature;

                    // import com.example.App
                    /*
                     * import com.example.secret.Hidden
                     */
                    import com.example.R
                    import com.example.BuildConfig
                    import com.example.feature.SamePackageHelper
                    import com.example.model.Outer.Inner as AliasedInner
                    import com.example.util.*;

                    const val FAKE_IMPORT = "import com.example.App"
                """.trimIndent(),
            ),
            SourceFixture(
                relativePath = "app/src/main/kotlin/com/example/model/Outer.kt",
                content = "package com.example.model\nclass Outer { class Inner }",
            ),
            SourceFixture(
                relativePath = "app/src/main/kotlin/com/example/util/Helpers.kt",
                content = "package com.example.util\nfun helper() = Unit",
            ),
        )

        val report = PackageDependencyAnalyzer.analyzeSources(sources)
        val featureTargets = report.edges
            .filter { it.fromPackage == "com.example.feature" }
            .map { it.toPackage }
        assertEquals(listOf("com.example.model", "com.example.util"), featureTargets)
        assertTrue(
            "Generated R/BuildConfig and commented imports must not fabricate a cycle with root package",
            report.bidirectionalPairs.isEmpty(),
        )
        assertTrue(report.cyclicSccs.isEmpty())
    }

    @Test
    fun fullRepoPackageDependencyReportIsDeterministicReadOnlyAndConfirmsListenNowDecoupling() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val hygieneDir = File(repoRoot, "app/src/test/resources/hygiene")
        assertTrue("Missing hygiene resources directory", hygieneDir.isDirectory)
        val beforeBaselines = snapshotDirectoryBytes(hygieneDir)

        val firstReport = PackageDependencyAnalyzer.analyzeRepository(repoRoot)
        val secondReport = PackageDependencyAnalyzer.analyzeRepository(repoRoot)
        assertEquals("Package dependency report must be deterministic", firstReport, secondReport)

        val firstMarkdown = PackageDependencyAnalyzer.renderMarkdownReport(firstReport)
        val secondMarkdown = PackageDependencyAnalyzer.renderMarkdownReport(secondReport)
        assertEquals("Markdown report must be byte-for-byte deterministic", firstMarkdown, secondMarkdown)

        assertTrue("Expected production Kotlin files scanned", firstReport.scannedFileCount > 100)
        assertTrue("Expected distinct production packages", firstReport.packages.size > 10)
        assertTrue("Expected directed package edges", firstReport.edges.isNotEmpty())

        // Verify RecentlyPlayedContainerStore no longer imports ListenNowLoader.
        val storeEdgeToUi = firstReport.edges.firstOrNull {
            it.fromPackage == "com.amplayer.navidrome.data" && it.toPackage == "com.amplayer.navidrome.ui"
        }
        val storeImportsToUi = storeEdgeToUi?.fileImports
            ?.get("app/src/main/kotlin/com/amplayer/navidrome/data/RecentlyPlayedContainerStore.kt")
            .orEmpty()
        assertFalse(
            "RecentlyPlayedContainerStore must not import ListenNowLoader",
            storeImportsToUi.any { it.contains("ListenNowLoader") },
        )

        val afterBaselines = snapshotDirectoryBytes(hygieneDir)
        assertEquals("Hygiene baseline file set must not change", beforeBaselines.keys, afterBaselines.keys)
        for ((name, beforeBytes) in beforeBaselines) {
            assertArrayEquals(
                "Hygiene baseline file '$name' must remain byte-for-byte unmodified",
                beforeBytes,
                afterBaselines.getValue(name),
            )
        }

        val summary = PackageDependencyAnalyzer.renderConciseSummary(firstReport)
        assertTrue(summary.contains("Package Dependency Observational Summary"))
        println(summary)

        val reportOutPath = System.getProperty("weilox.packageDepReportOut")?.takeIf { it.isNotBlank() }
            ?: System.getenv("WEILOX_PACKAGE_DEP_REPORT_OUT")?.takeIf { it.isNotBlank() }
        if (reportOutPath != null) {
            val outFile = File(reportOutPath)
            outFile.parentFile?.mkdirs()
            outFile.writeText(firstMarkdown, Charsets.UTF_8)
            assertFalse("Exported package dependency report must not be empty", outFile.readText().isEmpty())
        }
    }

    private fun snapshotDirectoryBytes(dir: File): Map<String, ByteArray> =
        dir.listFiles()
            ?.filter { it.isFile }
            ?.sortedBy { it.name }
            ?.associate { it.name to it.readBytes() }
            .orEmpty()
}

internal data class SourceFixture(
    val relativePath: String,
    val content: String,
)

internal data class PackageEdgeRecord(
    val fromPackage: String,
    val toPackage: String,
    val fileImports: Map<String, List<String>>,
) {
    val fileCount: Int get() = fileImports.size
}

internal data class BidirectionalPackagePair(
    val packageA: String,
    val packageB: String,
    val aToBFiles: Map<String, List<String>>,
    val bToAFiles: Map<String, List<String>>,
)

internal data class PackageDependencyReport(
    val scannedFileCount: Int,
    val packages: List<String>,
    val edges: List<PackageEdgeRecord>,
    val bidirectionalPairs: List<BidirectionalPackagePair>,
    val cyclicSccs: List<List<String>>,
) {
    val isAcyclic: Boolean get() = cyclicSccs.isEmpty()
}

internal object PackageDependencyAnalyzer {

    private val packageDeclRegex = Regex("""^\s*package\s+([A-Za-z0-9_.`]+)\s*;?""", RegexOption.MULTILINE)
    private val importDeclRegex = Regex(
        """^\s*import\s+([A-Za-z0-9_.`*]+)(?:\s+as\s+[A-Za-z0-9_`]+)?\s*;?""",
        RegexOption.MULTILINE,
    )

    fun analyzeRepository(repoRoot: File): PackageDependencyReport {
        val fixtures = KotlinHygieneScanner.productionKotlinFiles(repoRoot).map { file ->
            SourceFixture(
                relativePath = file.relativeTo(repoRoot).invariantSeparatorsPath,
                content = file.readText(Charsets.UTF_8),
            )
        }
        return analyzeSources(fixtures)
    }

    fun analyzeSources(sources: List<SourceFixture>): PackageDependencyReport {
        data class ParsedFile(
            val relativePath: String,
            val packageName: String,
            val rawImports: List<String>,
        )

        val parsedFiles = sources
            .sortedBy { it.relativePath }
            .mapNotNull { fixture ->
                val stripped = KotlinHygieneScanner.stripCommentsAndStrings(fixture.content)
                val pkg = packageDeclRegex.find(stripped)?.groupValues?.get(1)?.replace("`", "")
                    ?: return@mapNotNull null
                val imports = importDeclRegex.findAll(stripped)
                    .map { it.groupValues[1].replace("`", "") }
                    .toList()
                ParsedFile(
                    relativePath = fixture.relativePath,
                    packageName = pkg,
                    rawImports = imports,
                )
            }

        val knownPackages = parsedFiles.mapTo(sortedSetOf()) { it.packageName }
        val edgeMap = linkedMapOf<Pair<String, String>, MutableMap<String, MutableList<String>>>()

        for (file in parsedFiles) {
            for (rawImport in file.rawImports) {
                if (isGeneratedAndroidResourceImport(rawImport)) continue
                val targetPkg = resolveTargetPackage(rawImport, knownPackages) ?: continue
                if (targetPkg == file.packageName) continue
                val byFile = edgeMap.getOrPut(file.packageName to targetPkg) { linkedMapOf() }
                val importsForFile = byFile.getOrPut(file.relativePath) { mutableListOf() }
                if (rawImport !in importsForFile) {
                    importsForFile += rawImport
                }
            }
        }

        val edges = edgeMap.entries
            .sortedWith(compareBy({ it.key.first }, { it.key.second }))
            .map { (pair, byFile) ->
                PackageEdgeRecord(
                    fromPackage = pair.first,
                    toPackage = pair.second,
                    fileImports = byFile.entries
                        .sortedBy { it.key }
                        .associate { (path, imps) -> path to imps.sorted() },
                )
            }

        val edgeLookup = edges.associateBy { it.fromPackage to it.toPackage }
        val bidirectionalPairs = buildList {
            for (edge in edges) {
                if (edge.fromPackage < edge.toPackage) {
                    val reverse = edgeLookup[edge.toPackage to edge.fromPackage]
                    if (reverse != null) {
                        add(
                            BidirectionalPackagePair(
                                packageA = edge.fromPackage,
                                packageB = edge.toPackage,
                                aToBFiles = edge.fileImports,
                                bToAFiles = reverse.fileImports,
                            ),
                        )
                    }
                }
            }
        }

        val cyclicSccs = findCyclicSccs(knownPackages.toList(), edges)

        return PackageDependencyReport(
            scannedFileCount = parsedFiles.size,
            packages = knownPackages.toList(),
            edges = edges,
            bidirectionalPairs = bidirectionalPairs,
            cyclicSccs = cyclicSccs,
        )
    }

    fun renderConciseSummary(report: PackageDependencyReport): String = buildString {
        appendLine("Package Dependency Observational Summary:")
        appendLine(
            "  scannedFiles=${report.scannedFileCount}, packages=${report.packages.size}, " +
                "directedEdges=${report.edges.size}, bidirectionalPairs=${report.bidirectionalPairs.size}, " +
                "cyclicSccs=${report.cyclicSccs.size}",
        )
        if (report.bidirectionalPairs.isNotEmpty()) {
            appendLine("  bidirectionalPairs:")
            for (pair in report.bidirectionalPairs) {
                appendLine(
                    "    - ${pair.packageA} <-> ${pair.packageB} " +
                        "(${pair.aToBFiles.size} file(s) -> / ${pair.bToAFiles.size} file(s) <-)",
                )
            }
        }
    }.trimEnd()

    fun renderMarkdownReport(report: PackageDependencyReport): String = buildString {
        appendLine("# Production Kotlin Package Dependency Report (Read-Only Observational)")
        appendLine()
        appendLine("- Scanned production Kotlin files: `${report.scannedFileCount}`")
        appendLine("- Distinct production packages: `${report.packages.size}`")
        appendLine("- Directed inter-package edges: `${report.edges.size}`")
        appendLine("- Bidirectional package pairs: `${report.bidirectionalPairs.size}`")
        appendLine("- Strongly connected components (size >= 2): `${report.cyclicSccs.size}`")
        appendLine()

        appendLine("## Bidirectional Package Pairs")
        appendLine()
        if (report.bidirectionalPairs.isEmpty()) {
            appendLine("_None detected._")
        } else {
            appendLine("| Package A | Package B | A -> B Files | B -> A Files |")
            appendLine("| :--- | :--- | ---: | ---: |")
            for (pair in report.bidirectionalPairs) {
                appendLine("| `${pair.packageA}` | `${pair.packageB}` | ${pair.aToBFiles.size} | ${pair.bToAFiles.size} |")
            }
            appendLine()
            for (pair in report.bidirectionalPairs) {
                appendLine("### `${pair.packageA}` <-> `${pair.packageB}`")
                appendLine()
                appendLine("- **A -> B** (`${pair.aToBFiles.size}` file(s)):")
                for ((path, imps) in pair.aToBFiles) {
                    appendLine("  - `$path`: ${imps.joinToString(", ") { "`$it`" }}")
                }
                appendLine("- **B -> A** (`${pair.bToAFiles.size}` file(s)):")
                for ((path, imps) in pair.bToAFiles) {
                    appendLine("  - `$path`: ${imps.joinToString(", ") { "`$it`" }}")
                }
                appendLine()
            }
        }

        appendLine("## Strongly Connected Components (Size >= 2)")
        appendLine()
        if (report.cyclicSccs.isEmpty()) {
            appendLine("_None detected._")
        } else {
            report.cyclicSccs.forEachIndexed { idx, scc ->
                appendLine("${idx + 1}. (${scc.size} packages): ${scc.joinToString(", ") { "`$it`" }}")
            }
        }
        appendLine()

        appendLine("## Directed Package Edges (${report.edges.size})")
        appendLine()
        appendLine("| From Package | To Package | Inducing Files |")
        appendLine("| :--- | :--- | ---: |")
        for (edge in report.edges) {
            appendLine("| `${edge.fromPackage}` | `${edge.toPackage}` | ${edge.fileCount} |")
        }
    }

    private fun isGeneratedAndroidResourceImport(rawImport: String): Boolean =
        rawImport.endsWith(".R") || rawImport.contains(".R.") || rawImport.endsWith(".BuildConfig")

    private fun resolveTargetPackage(rawImport: String, knownPackages: Set<String>): String? {
        var candidate = rawImport.removeSuffix(".*")
        while (true) {
            if (candidate in knownPackages) return candidate
            val dot = candidate.lastIndexOf('.')
            if (dot <= 0) return null
            candidate = candidate.substring(0, dot)
        }
    }

    private fun findCyclicSccs(
        packages: List<String>,
        edges: List<PackageEdgeRecord>,
    ): List<List<String>> {
        val adjacency = linkedMapOf<String, MutableList<String>>()
        for (pkg in packages) adjacency[pkg] = mutableListOf()
        for (edge in edges) {
            adjacency.getOrPut(edge.fromPackage) { mutableListOf() }.add(edge.toPackage)
        }

        var nextIndex = 0
        val indices = hashMapOf<String, Int>()
        val lowLinks = hashMapOf<String, Int>()
        val onStack = hashSetOf<String>()
        val stack = mutableListOf<String>()
        val cyclicSccs = mutableListOf<List<String>>()

        fun strongConnect(node: String) {
            indices[node] = nextIndex
            lowLinks[node] = nextIndex
            nextIndex++
            stack.add(node)
            onStack.add(node)

            for (neighbor in adjacency[node].orEmpty()) {
                if (neighbor !in indices) {
                    strongConnect(neighbor)
                    lowLinks[node] = minOf(lowLinks.getValue(node), lowLinks.getValue(neighbor))
                } else if (neighbor in onStack) {
                    lowLinks[node] = minOf(lowLinks.getValue(node), indices.getValue(neighbor))
                }
            }

            if (lowLinks.getValue(node) == indices.getValue(node)) {
                val component = mutableListOf<String>()
                while (true) {
                    val member = stack.removeAt(stack.lastIndex)
                    onStack.remove(member)
                    component.add(member)
                    if (member == node) break
                }
                if (component.size >= 2) {
                    cyclicSccs.add(component.sorted())
                }
            }
        }

        for (pkg in packages) {
            if (pkg !in indices) {
                strongConnect(pkg)
            }
        }

        return cyclicSccs.sortedWith(compareBy({ it.first() }, { it.size }))
    }
}
