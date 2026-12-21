package com.amplayer.navidrome.hygiene

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Zero-dependency mechanical code-hygiene & anti-hallucination guard suite.
 * Runs automatically as part of `:app:testDebugUnitTest` and root `verifyJvm`.
 *
 * Ratchet policy: legacy violations are locked in `app/src/test/resources/hygiene/` baseline files
 * (monotonic decrease only); any new violation or regression fails immediately with exact
 * `path:line` coordinates and remediation guidance.
 */
class CodeHygieneGuardTest {

    private companion object {
        val TODO_CALL_REGEX = Regex("\\bTODO\\s*\\(")
        val NOT_IMPLEMENTED_REGEX = Regex("\\bNotImplementedError\\b")
        val COMMENT_PLACEHOLDER_REGEX = Regex("\\b(TODO|FIXME|HACK|WORKAROUND)\\b")
        val INCLUDE_MODULE_REGEX = Regex("include\\s*\\(([^)]+)\\)")
        val QUOTED_MODULE_REGEX = Regex("\"(:[^\"]+)\"")
    }

    private fun assertStrictRatchetClean(kind: BaselineKind) {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val (_, report) = HygieneMetricCollector.evaluate(repoRoot = repoRoot, kind = kind)
        assertTrue(report.formatSummary(), !report.hasBlockingIssues)
    }

    /**
     * Guard 1: Production `.kt` file line-count ratchet (`:app` and `:core:*` `src/main`).
     * New files must be <= 500 lines; legacy >500-line files must match their tightened baseline.
     */
    @Test
    fun productionKotlinFileLineCountRatchet() {
        assertStrictRatchetClean(BaselineKind.FILE_LINE_COUNT)
    }

    /**
     * Guard 2: `@Composable` parameter explosion ratchet.
     * New `@Composable` functions must have <= 15 parameters (group into immutable State/Actions);
     * legacy >15-parameter functions must match their tightened baseline with conservative overload checks.
     */
    @Test
    fun composableParameterCountRatchet() {
        assertStrictRatchetClean(BaselineKind.COMPOSABLE_PARAM_COUNT)
    }

    /**
     * Guard 3: Coroutine/`suspend` CancellationException swallowing ratchet.
     * Catches bare `runCatching {` and broad `catch (e: Exception/Throwable)` without nearby
     * `CancellationException` handling inside `suspend` functions or coroutine builder blocks.
     */
    @Test
    fun coroutineCancellationSwallowingRatchet() {
        assertStrictRatchetClean(BaselineKind.COROUTINE_CANCELLATION)
    }

    /**
     * Guard 4: Dead-code `@Suppress` ratchet (`:app` and `:core:*` `src/main`).
     * Locks `UNUSED_VARIABLE`, `UNUSED_PARAMETER`, `UNUSED_EXPRESSION`, `UNREACHABLE_CODE`
     * suppressions to their tightened baseline.
     */
    @Test
    fun deadCodeSuppressRatchet() {
        assertStrictRatchetClean(BaselineKind.DEAD_CODE_SUPPRESS)
    }

    /**
     * Guard 5: Non-negotiable zero-tolerance production red lines (no baseline):
     * - No `fallbackToDestructiveMigration` in production code.
     * - No field `@Inject` in `AmPlayerApp.kt` (isolatedProcess safety).
     * - No `TODO()`, `NotImplementedError`, or comment `TODO`/`FIXME`/`HACK`/`WORKAROUND` placeholders.
     */
    @Test
    fun nonNegotiableProductionRedLines() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val violations = mutableListOf<String>()

        for (file in KotlinHygieneScanner.productionKotlinFiles(repoRoot)) {
            val relPath = file.relativeTo(repoRoot).invariantSeparatorsPath
            val raw = file.readText()
            val stripped = KotlinHygieneScanner.stripCommentsAndStrings(raw)

            if ("fallbackToDestructiveMigration" in stripped) {
                val idx = stripped.indexOf("fallbackToDestructiveMigration")
                val lineNo = KotlinHygieneScanner.lineNumberAt(stripped, idx)
                violations += "$relPath:$lineNo — Forbidden `fallbackToDestructiveMigration` in production code. " +
                    "Write an explicit Room Migration with schema test coverage instead."
            }

            if (relPath == "app/src/main/kotlin/com/amplayer/navidrome/AmPlayerApp.kt") {
                val injectIdx = stripped.indexOf("@Inject")
                if (injectIdx >= 0) {
                    val lineNo = KotlinHygieneScanner.lineNumberAt(stripped, injectIdx)
                    violations += "$relPath:$lineNo — Forbidden field `@Inject` in AmPlayerApp. " +
                        "QuickJS sandbox runs with android:isolatedProcess=\"true\"; resolve dependencies lazily via EntryPointAccessors after Process.isIsolated() guard."
                }
            }

            for (m in TODO_CALL_REGEX.findAll(stripped)) {
                val lineNo = KotlinHygieneScanner.lineNumberAt(stripped, m.range.first)
                violations += "$relPath:$lineNo — Forbidden `TODO(...)` placeholder call in production code."
            }
            for (m in NOT_IMPLEMENTED_REGEX.findAll(stripped)) {
                val lineNo = KotlinHygieneScanner.lineNumberAt(stripped, m.range.first)
                violations += "$relPath:$lineNo — Forbidden `NotImplementedError` placeholder in production code."
            }
            for (comment in KotlinHygieneScanner.extractCommentLines(raw)) {
                val m = COMMENT_PLACEHOLDER_REGEX.find(comment.text)
                if (m != null) {
                    violations += "$relPath:${comment.lineNumber} — Forbidden placeholder marker `${m.value}` in production comment: ${comment.text.trim().take(100)}"
                }
            }
        }

        assertTrue(
            "Non-negotiable production red-line violations (${violations.size}):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    /**
     * Guard 6: Anti-hallucination guard for `compose_stability_config.conf`.
     * Every explicit non-wildcard `com.amplayer.*` FQCN must match a real declared type in `src/main`.
     */
    @Test
    fun composeStabilityConfigClassesExistInProductionSource() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val confFile = File(repoRoot, "compose_stability_config.conf")
        assertTrue("Missing compose_stability_config.conf at ${confFile.absolutePath}", confFile.isFile)

        val declaredTypes = hashSetOf<String>()
        for (file in KotlinHygieneScanner.productionKotlinFiles(repoRoot)) {
            val stripped = KotlinHygieneScanner.stripCommentsAndStrings(file.readText())
            declaredTypes += KotlinHygieneScanner.collectDeclaredTypeFqcns(stripped)
        }

        val violations = mutableListOf<String>()
        var checked = 0
        confFile.readLines().forEachIndexed { idx, rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("//")) return@forEachIndexed
            if (!trimmed.startsWith("com.amplayer.") || '*' in trimmed) return@forEachIndexed
            checked++
            if (trimmed !in declaredTypes) {
                violations += "compose_stability_config.conf:${idx + 1} — Explicit class `$trimmed` does not exist " +
                    "in production `src/main` sources. Update or remove stale/hallucinated entry."
            }
        }

        assertTrue("Expected at least 30 explicit com.amplayer.* entries in compose_stability_config.conf", checked >= 30)
        assertTrue(
            "Stale or hallucinated entries in compose_stability_config.conf (${violations.size}):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    /**
     * Guard 7: Ghost Markdown document reference ratchet in production code comments.
     * Any `*.md` referenced in `src/main` comments (excluding `http(s)://` URLs) must exist in the repo
     * or match its tightened baseline in `ghost-doc-refs-baseline.txt`.
     */
    @Test
    fun ghostDocCommentReferencesRatchet() {
        assertStrictRatchetClean(BaselineKind.GHOST_DOC_REFS)
    }

    /**
     * Guard 8: Anti-hallucination guard ensuring every module in `settings.gradle.kts` (except `:benchmark`)
     * is wired into root `verifyJvm` and registered in `ModuleBoundaryRules.kt`.
     */
    @Test
    fun allSettingsModulesWiredIntoVerifyJvm() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val settingsFile = File(repoRoot, "settings.gradle.kts")
        val rootBuildFile = File(repoRoot, "build.gradle.kts")
        val boundaryRulesFile = File(
            repoRoot,
            "build-logic/convention/src/main/kotlin/com/amplayer/navidrome/buildlogic/ModuleBoundaryRules.kt",
        )

        val settingsText = KotlinHygieneScanner.stripCommentsOnly(settingsFile.readText())
        val includedModules = INCLUDE_MODULE_REGEX.findAll(settingsText)
            .flatMap { m -> QUOTED_MODULE_REGEX.findAll(m.groupValues[1]).map { it.groupValues[1] } }
            .distinct()
            .sorted()
            .toList()
        assertTrue("Expected included modules in settings.gradle.kts", includedModules.size >= 15)

        val rootBuildText = KotlinHygieneScanner.stripCommentsOnly(rootBuildFile.readText())
        val violations = mutableListOf<String>()

        if ("tasks.register(\"verifyJvm\")" !in rootBuildText || "dependsOn(\"verifyModuleBoundaries\")" !in rootBuildText) {
            violations += "build.gradle.kts — Root `verifyJvm` task must remain registered and depend on `verifyModuleBoundaries`."
        }
        val requiredWirings = listOf(
            "com.android.application" to ":testDebugUnitTest",
            "com.android.library" to ":testDebugUnitTest",
            "org.jetbrains.kotlin.jvm" to ":test",
        )
        for ((pluginId, taskSuffix) in requiredWirings) {
            if ("\"$pluginId\"" !in rootBuildText || taskSuffix !in rootBuildText) {
                violations += "build.gradle.kts — Root `verifyJvm` must wire plugin `$pluginId` to `$taskSuffix`."
            }
        }

        val boundaryRulesText = boundaryRulesFile.readText()
        val verifyJvmPlugins = listOf(
            "amplayer.android.application",
            "amplayer.android.library",
            "amplayer.jvm.library",
            "com.android.application",
            "com.android.library",
            "org.jetbrains.kotlin.jvm",
        )

        for (modulePath in includedModules) {
            if (modulePath == ":benchmark") continue
            val moduleDirPath = modulePath.removePrefix(":").replace(':', '/')
            val moduleBuildFile = File(repoRoot, "$moduleDirPath/build.gradle.kts")
            if (!moduleBuildFile.isFile) {
                violations += "$moduleDirPath/build.gradle.kts — Missing build script for included module `$modulePath`."
                continue
            }
            val buildText = KotlinHygieneScanner.stripCommentsOnly(moduleBuildFile.readText())
            val hasWiredPlugin = verifyJvmPlugins.any { "\"$it\"" in buildText } ||
                "libs.plugins.android.application" in buildText ||
                "libs.plugins.android.library" in buildText ||
                "libs.plugins.kotlin.jvm" in buildText
            if (!hasWiredPlugin) {
                violations += "$moduleDirPath/build.gradle.kts — Module `$modulePath` does not apply a plugin wired into root `verifyJvm`."
            }
            if ("modulePath = \"$modulePath\"" !in boundaryRulesText) {
                violations += "build-logic/.../ModuleBoundaryRules.kt — Module `$modulePath` is missing a registered boundary rule."
            }
        }

        assertTrue(
            "Module verifyJvm wiring violations (${violations.size}):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }
}
