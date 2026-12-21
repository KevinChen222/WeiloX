package com.amplayer.navidrome.hygiene

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Automated documentation integrity & anti-hallucination guard suite.
 * Runs automatically as part of `:app:testDebugUnitTest` and root `verifyJvm`.
 *
 * Prevents documentation drift, dead relative links, fabricated file/module paths,
 * unbounded `DEVELOPER_GUIDE.md` bloat, and accidental machine-local privacy leaks.
 */
class DocIntegrityTest {

    private companion object {
        const val DEVELOPER_GUIDE_MAX_BYTES = 16_384L

        val MARKDOWN_LINK_REGEX = Regex("!?\\[[^\\]]*]\\(([^)\\r\\n]+)\\)")
        val INLINE_BACKTICK_REGEX = Regex("(?<!`)`([^`\\r\\n]+)`(?!`)")
        val REPO_PATH_PREFIXES = listOf("app/", "core/", "build-logic/", "docs/", "gradle/", "scripts/")
        val MODULE_PATH_REGEX = Regex("^:(?:app|benchmark|core:[A-Za-z0-9_-]+)$")
        val LINE_SUFFIX_REGEX = Regex("(?::\\d+(?:-\\d+)?|#L\\d+(?:-L\\d+)?)$")
        val INCLUDE_MODULE_REGEX = Regex("include\\s*\\(([^)]+)\\)")
        val QUOTED_MODULE_REGEX = Regex("\"(:[^\"]+)\"")

        // Constructed dynamically so privacy regex scanners do not false-positive on this guard test.
        val FORBIDDEN_PRIVACY_PATTERNS: List<Pair<String, Regex>> = listOf(
            "unix home path" to Regex("/" + "home/"),
            "shared mount path" to Regex("/" + "mnt/" + "shared/"),
            "loopback IP" to Regex("127\\.0\\." + "0\\.1"),
            "local server hostname" to Regex("pi-" + "web"),
            "local release keystore filename" to Regex("weilox-" + "release\\.jks"),
        )
    }

    private fun publicMarkdownDocs(repoRoot: File): List<File> {
        val files = mutableListOf<File>()
        val devGuide = File(repoRoot, "DEVELOPER_GUIDE.md")
        if (devGuide.isFile) files += devGuide
        val readme = File(repoRoot, "README.md")
        if (readme.isFile) files += readme
        val docsDir = File(repoRoot, "docs")
        if (docsDir.isDirectory) {
            docsDir.listFiles { f -> f.isFile && f.extension.equals("md", ignoreCase = true) }
                ?.sortedBy { it.name }
                ?.let { files += it }
        }
        return files
    }

    private fun nonFencedLines(file: File): List<Pair<Int, String>> {
        val result = mutableListOf<Pair<Int, String>>()
        var inFence = false
        file.readLines().forEachIndexed { idx, line ->
            val trimmed = line.trimStart()
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                inFence = !inFence
                return@forEachIndexed
            }
            if (!inFence) {
                result += (idx + 1) to line
            }
        }
        return result
    }

    @Test
    fun allPublicMarkdownRelativeLinksResolveToExistingTargets() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val docs = publicMarkdownDocs(repoRoot)
        assertTrue("Expected DEVELOPER_GUIDE.md, README.md, and docs/*.md", docs.size >= 3)

        val violations = mutableListOf<String>()
        for (doc in docs) {
            val relDoc = doc.relativeTo(repoRoot).invariantSeparatorsPath
            for ((lineNo, line) in nonFencedLines(doc)) {
                val searchableLine = INLINE_BACKTICK_REGEX.replace(line, "")
                for (match in MARKDOWN_LINK_REGEX.findAll(searchableLine)) {
                    var rawTarget = match.groupValues[1].trim()
                    if (rawTarget.startsWith("<") && rawTarget.endsWith(">")) {
                        rawTarget = rawTarget.substring(1, rawTarget.length - 1).trim()
                    } else {
                        rawTarget = rawTarget.substringBefore(' ').trim()
                    }
                    if (rawTarget.isEmpty() ||
                        rawTarget.startsWith("#") ||
                        rawTarget.startsWith("http://", ignoreCase = true) ||
                        rawTarget.startsWith("https://", ignoreCase = true) ||
                        rawTarget.startsWith("mailto:", ignoreCase = true)
                    ) {
                        continue
                    }
                    val pathWithoutFragment = rawTarget.substringBefore('#').substringBefore('?')
                    if (pathWithoutFragment.isEmpty()) continue
                    val resolved = File(doc.parentFile, pathWithoutFragment).canonicalFile
                    if (!resolved.exists()) {
                        violations += "$relDoc:$lineNo — Broken relative link `$rawTarget` (resolved to `${resolved.path}`)."
                    }
                }
            }
        }

        assertTrue(
            "Broken relative Markdown links (${violations.size}):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun architectureDocsBacktickRepoPathsAndModulesExist() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val settingsText = KotlinHygieneScanner.stripCommentsOnly(File(repoRoot, "settings.gradle.kts").readText())
        val validModules = INCLUDE_MODULE_REGEX.findAll(settingsText)
            .flatMap { m -> QUOTED_MODULE_REGEX.findAll(m.groupValues[1]).map { it.groupValues[1] } }
            .toSet()

        val targetDocs = listOf(
            File(repoRoot, "DEVELOPER_GUIDE.md"),
            File(repoRoot, "docs/ARCHITECTURE_INVARIANTS.md"),
        )
        val violations = mutableListOf<String>()

        for (doc in targetDocs) {
            val relDoc = doc.relativeTo(repoRoot).invariantSeparatorsPath
            if (!doc.isFile) {
                violations += "$relDoc — Required architecture document does not exist."
                continue
            }
            for ((lineNo, line) in nonFencedLines(doc)) {
                for (match in INLINE_BACKTICK_REGEX.findAll(line)) {
                    val token = match.groupValues[1].trim()
                    if (token.isEmpty() || token.any { it.isWhitespace() }) continue

                    if (REPO_PATH_PREFIXES.any { token.startsWith(it) }) {
                        if ('*' in token || '<' in token || '>' in token || "..." in token ||
                            "build/" in token || '{' in token || '}' in token || '$' in token
                        ) {
                            continue
                        }
                        val cleanPath = LINE_SUFFIX_REGEX.replace(token, "").trimEnd('/')
                        if (cleanPath.isEmpty()) continue
                        val target = File(repoRoot, cleanPath)
                        if (!target.exists()) {
                            violations += "$relDoc:$lineNo — Non-existent repo path `$token`."
                        }
                    } else if (MODULE_PATH_REGEX.matches(token)) {
                        if (token !in validModules) {
                            violations += "$relDoc:$lineNo — Module `$token` does not exist in settings.gradle.kts."
                        }
                    }
                }
            }
        }

        assertTrue(
            "Architecture doc path/module integrity violations (${violations.size}):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun developerGuideStaysWithin16KbBudget() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val devGuide = File(repoRoot, "DEVELOPER_GUIDE.md")
        assertTrue("Missing DEVELOPER_GUIDE.md", devGuide.isFile)
        val actualBytes = devGuide.length()
        assertTrue(
            "DEVELOPER_GUIDE.md is $actualBytes bytes, exceeding the $DEVELOPER_GUIDE_MAX_BYTES-byte (16 KB) ceiling. " +
                "Move deep-dive reference material to docs/ARCHITECTURE_INVARIANTS.md instead of compressing into dense lines.",
            actualBytes <= DEVELOPER_GUIDE_MAX_BYTES,
        )
    }

    @Test
    fun publicMarkdownDocsContainZeroLocalPrivacyLeaks() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val docs = publicMarkdownDocs(repoRoot)
        val violations = mutableListOf<String>()

        for (doc in docs) {
            val relDoc = doc.relativeTo(repoRoot).invariantSeparatorsPath
            doc.readLines().forEachIndexed { idx, line ->
                for ((label, regex) in FORBIDDEN_PRIVACY_PATTERNS) {
                    if (regex.containsMatchIn(line)) {
                        violations += "$relDoc:${idx + 1} — Forbidden $label matched: ${line.trim().take(120)}"
                    }
                }
            }
        }

        assertTrue(
            "Local privacy leak patterns found in public docs (${violations.size}):\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }
}
