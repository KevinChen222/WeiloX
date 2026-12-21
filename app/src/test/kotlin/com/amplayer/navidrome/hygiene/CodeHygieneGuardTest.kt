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
        const val MAX_NEW_FILE_LINES = 500
        const val MAX_NEW_COMPOSABLE_PARAMS = 15

        val DEAD_CODE_SUPPRESS_TOKENS = listOf(
            "UNUSED_VARIABLE",
            "UNUSED_PARAMETER",
            "UNUSED_EXPRESSION",
            "UNREACHABLE_CODE",
        )

        val SUPPRESS_ANNOTATION_REGEX = Regex("@(?:file:)?Suppress\\s*\\(([^)]*)\\)")
        val TODO_CALL_REGEX = Regex("\\bTODO\\s*\\(")
        val NOT_IMPLEMENTED_REGEX = Regex("\\bNotImplementedError\\b")
        val COMMENT_PLACEHOLDER_REGEX = Regex("\\b(TODO|FIXME|HACK|WORKAROUND)\\b")
        val URL_REGEX = Regex("https?://\\S+")
        val MARKDOWN_REF_REGEX = Regex("(?<![A-Za-z0-9_./-])([A-Za-z0-9_./-]+\\.md)\\b")
        val INCLUDE_MODULE_REGEX = Regex("include\\s*\\(([^)]+)\\)")
        val QUOTED_MODULE_REGEX = Regex("\"(:[^\"]+)\"")
    }

    private fun baselineFile(repoRoot: File, name: String): File =
        File(repoRoot, "app/src/test/resources/hygiene/$name")

    /**
     * Guard 1: Production `.kt` file line-count ratchet (`:app` and `:core:*` `src/main`).
     * New files must be <= 500 lines; legacy >500-line files are locked to actual <= baseline.
     */
    @Test
    fun productionKotlinFileLineCountRatchet() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val baseline = KotlinHygieneScanner.loadIntBaseline(
            baselineFile(repoRoot, "file-line-count-baseline.txt"),
        )
        val violations = mutableListOf<String>()

        for (file in KotlinHygieneScanner.productionKotlinFiles(repoRoot)) {
            val relPath = file.relativeTo(repoRoot).invariantSeparatorsPath
            val lineCount = file.readLines().size
            val limit = baseline[relPath] ?: MAX_NEW_FILE_LINES
            if (lineCount > limit) {
                val kind = if (relPath in baseline) "exceeded baseline $limit" else "exceeded hard limit $MAX_NEW_FILE_LINES"
                violations += "$relPath:1 — $lineCount lines ($kind). Split cohesive delegates/components; do not raise the baseline."
            }
        }

        assertTrue(
            "Production Kotlin file line-count ratchet violations (${violations.size}):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    /**
     * Guard 2: `@Composable` parameter explosion ratchet.
     * New `@Composable` functions must have <= 15 parameters (group into immutable State/Actions);
     * legacy >15-parameter functions are locked to actual <= baseline.
     */
    @Test
    fun composableParameterCountRatchet() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val baseline = KotlinHygieneScanner.loadIntBaseline(
            baselineFile(repoRoot, "composable-param-count-baseline.txt"),
        )
        val violations = mutableListOf<String>()

        for (file in KotlinHygieneScanner.productionKotlinFiles(repoRoot)) {
            val relPath = file.relativeTo(repoRoot).invariantSeparatorsPath
            val stripped = KotlinHygieneScanner.stripCommentsAndStrings(file.readText())
            val overLimit = KotlinHygieneScanner.parseComposableFunctions(relPath, stripped)
                .filter { it.paramCount > MAX_NEW_COMPOSABLE_PARAMS }
            if (overLimit.isEmpty()) continue

            val seenNames = mutableMapOf<String, Int>()
            for (info in overLimit) {
                val occ = (seenNames[info.functionName] ?: 0) + 1
                seenNames[info.functionName] = occ
                val key = if (occ == 1) {
                    "${info.relativePath}::${info.functionName}"
                } else {
                    "${info.relativePath}::${info.functionName}#$occ"
                }
                val limit = baseline[key] ?: MAX_NEW_COMPOSABLE_PARAMS
                if (info.paramCount > limit) {
                    violations += "${info.relativePath}:${info.lineNumber} — @Composable ${info.functionName} " +
                        "has ${info.paramCount} params (limit: $limit). Group related inputs into @Immutable State/Actions objects."
                }
            }
        }

        assertTrue(
            "@Composable parameter explosion ratchet violations (${violations.size}):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    /**
     * Guard 3: Coroutine/`suspend` CancellationException swallowing ratchet.
     * Catches bare `runCatching {` and broad `catch (e: Exception/Throwable)` without nearby
     * `CancellationException` handling inside `suspend` functions or coroutine builder blocks.
     */
    @Test
    fun coroutineCancellationSwallowingRatchet() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val baseline = KotlinHygieneScanner.loadIntBaseline(
            baselineFile(repoRoot, "coroutine-cancellation-baseline.txt"),
        )
        val violations = mutableListOf<String>()

        for (file in KotlinHygieneScanner.productionKotlinFiles(repoRoot)) {
            val relPath = file.relativeTo(repoRoot).invariantSeparatorsPath
            val raw = file.readText()
            val stripped = KotlinHygieneScanner.stripCommentsAndStrings(raw)
            val findings = KotlinHygieneScanner.scanCoroutineCancellationFindings(relPath, raw, stripped)
            if (findings.isEmpty()) continue

            for (kind in CoroutineFindingKind.entries) {
                val kindFindings = findings.filter { it.kind == kind }
                if (kindFindings.isEmpty()) continue
                val key = "$relPath|${kind.key}"
                val limit = baseline[key] ?: 0
                if (kindFindings.size > limit) {
                    val guidance = when (kind) {
                        CoroutineFindingKind.RUN_CATCHING ->
                            "Replace `runCatching {` with `com.amplayer.navidrome.core.common.coroutines.runSuspendCatching {`."
                        CoroutineFindingKind.BROAD_CATCH ->
                            "Rethrow `CancellationException` before catching broad `Exception`/`Throwable`."
                    }
                    val coords = kindFindings.joinToString(", ") { "${it.relativePath}:${it.lineNumber}" }
                    violations += "$key — found ${kindFindings.size} (limit: $limit) at [$coords]. $guidance"
                }
            }
        }

        assertTrue(
            "Coroutine CancellationException swallowing ratchet violations (${violations.size}):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    /**
     * Guard 4: Dead-code `@Suppress` ratchet (`:app` and `:core:*` `src/main`).
     * Locks `UNUSED_VARIABLE`, `UNUSED_PARAMETER`, `UNUSED_EXPRESSION`, `UNREACHABLE_CODE`
     * suppressions to actual <= baseline (33 legacy items).
     */
    @Test
    fun deadCodeSuppressRatchet() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val baseline = KotlinHygieneScanner.loadIntBaseline(
            baselineFile(repoRoot, "dead-code-suppress-baseline.txt"),
        )
        val violations = mutableListOf<String>()

        for (file in KotlinHygieneScanner.productionKotlinFiles(repoRoot)) {
            val relPath = file.relativeTo(repoRoot).invariantSeparatorsPath
            val noComments = KotlinHygieneScanner.stripCommentsOnly(file.readText())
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
            if (findings.isEmpty()) continue
            val limit = baseline[relPath] ?: 0
            if (findings.size > limit) {
                val details = findings.joinToString(", ") { "${it.relativePath}:${it.lineNumber}(${it.token})" }
                violations += "$relPath — ${findings.size} dead-code @Suppress items (limit: $limit): [$details]. " +
                    "Delete unused code instead of suppressing compiler warnings."
            }
        }

        assertTrue(
            "Dead-code @Suppress ratchet violations (${violations.size}):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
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
     * or be locked in `ghost-doc-refs-baseline.txt` (monotonic decrease only).
     */
    @Test
    fun ghostDocCommentReferencesRatchet() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val baseline = KotlinHygieneScanner.loadIntBaseline(
            baselineFile(repoRoot, "ghost-doc-refs-baseline.txt"),
        )
        val ignoredDirs = setOf(".git", ".gradle", ".idea", ".kotlin", "build", "dist", "release", "third-party")
        val existingMdBasenames = repoRoot.walkTopDown()
            .onEnter { dir -> dir == repoRoot || dir.name !in ignoredDirs }
            .filter { it.isFile && it.extension.equals("md", ignoreCase = true) }
            .map { it.name }
            .toSet()

        val violations = mutableListOf<String>()

        for (file in KotlinHygieneScanner.productionKotlinFiles(repoRoot)) {
            val relPath = file.relativeTo(repoRoot).invariantSeparatorsPath
            val ghostHitsByRef = linkedMapOf<String, MutableList<Int>>()

            for (comment in KotlinHygieneScanner.extractCommentLines(file.readText())) {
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
                val limit = baseline[key] ?: 0
                if (lines.size > limit) {
                    val coords = lines.joinToString(", ") { "$relPath:$it" }
                    violations += "$key — ${lines.size} ghost doc reference(s) (limit: $limit) at [$coords]. " +
                        "Point comments to an existing doc or remove the stale `.md` citation."
                }
            }
        }

        assertTrue(
            "Ghost Markdown reference violations in production comments (${violations.size}):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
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
