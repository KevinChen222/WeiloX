package com.amplayer.navidrome.i18n

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Automated bilingual purity regression guard (Stage 5):
 * 1. Every `values/strings*.xml` and `values-zh-rCN/strings*.xml` across `:app` and `:core:*`
 *    must maintain 100% key parity with zero duplicates and zero CJK characters in default English
 *    resources (except the explicit language-picker autonym `settings_language_zh_cn`).
 * 2. Production Kotlin files under `:app` and UI/service core modules must contain zero hardcoded
 *    CJK string literals in user-facing code (comments, protocol sync constants, and explicit CJK
 *    detection regexes excluded).
 */
class BilingualLocalizationPurityTest {

    private val cjkRegex = Regex("[\u4E00-\u9FFF]")
    private val cjkStringLiteralRegex = Regex("\"[^\"\\n]*[\u4E00-\u9FFF][^\"\\n]*\"")

    /** Language-picker autonym that intentionally displays "简体中文" in English UI. */
    private val allowedEnCjkStringKeys = setOf("settings_language_zh_cn")

    /** Cloud sync protocol identifiers that must remain stable across locales. */
    private val allowedProtocolConstants = listOf(
        "WeiloX·每日推荐",
        "WeiloX·不推荐",
    )

    private fun resolveRepoRoot(): File {
        var current = File(System.getProperty("user.dir") ?: ".").canonicalFile
        repeat(6) {
            if (File(current, "settings.gradle.kts").isFile && File(current, "app/src/main/res").isDirectory) {
                return current
            }
            current = current.parentFile ?: return current
        }
        error("Unable to locate repository root from ${System.getProperty("user.dir")}")
    }

    private fun discoverStringResourceDirs(repoRoot: File): List<File> {
        val ignoredDirs = setOf(".git", ".gradle", ".idea", ".kotlin", "build", "dist", "release", "third-party")
        fun File.hasStringsXml(): Boolean =
            isDirectory && listFiles { f -> f.isFile && f.name.startsWith("strings") && f.name.endsWith(".xml") }
                ?.isNotEmpty() == true

        return repoRoot.walkTopDown()
            .onEnter { dir -> dir == repoRoot || dir.name !in ignoredDirs }
            .filter { dir ->
                dir.isDirectory &&
                    dir.name == "res" &&
                    dir.parentFile?.name == "main" &&
                    dir.parentFile?.parentFile?.name == "src" &&
                    (File(dir, "values").hasStringsXml() || File(dir, "values-zh-rCN").hasStringsXml())
            }
            .sortedBy { it.relativeTo(repoRoot).path }
            .toList()
    }

    @Test
    fun allStringResourcesHaveExactKeyParityAndZeroCjkInDefaultEnglish() {
        val repoRoot = resolveRepoRoot()
        val moduleResDirs = discoverStringResourceDirs(repoRoot)

        assertTrue(
            "Expected at least 6 localized resource directories, found ${moduleResDirs.size}",
            moduleResDirs.size >= 6,
        )

        val violations = mutableListOf<String>()
        val factory = DocumentBuilderFactory.newInstance()

        for (resDir in moduleResDirs) {
            val relResDir = resDir.relativeTo(repoRoot).path
            val enFiles = File(resDir, "values")
                .listFiles { f -> f.isFile && f.name.startsWith("strings") && f.name.endsWith(".xml") }
                ?.sortedBy { it.name }
                .orEmpty()
            val zhFiles = File(resDir, "values-zh-rCN")
                .listFiles { f -> f.isFile && f.name.startsWith("strings") && f.name.endsWith(".xml") }
                ?.sortedBy { it.name }
                .orEmpty()

            val enEntries = linkedMapOf<String, String>()
            val zhEntries = linkedMapOf<String, String>()

            fun parseFiles(files: List<File>, target: MutableMap<String, String>, checkNoCjk: Boolean) {
                for (file in files) {
                    val doc = factory.newDocumentBuilder().parse(file)
                    val children = doc.documentElement.childNodes
                    for (i in 0 until children.length) {
                        val node = children.item(i) as? Element ?: continue
                        if (node.tagName != "string" && node.tagName != "plurals") continue
                        val name = node.getAttribute("name")
                        val text = node.textContent.orEmpty()
                        if (target.containsKey(name)) {
                            violations += "Duplicate key '$name' in ${file.relativeTo(repoRoot).path}"
                        }
                        target[name] = text
                        if (checkNoCjk && name !in allowedEnCjkStringKeys && cjkRegex.containsMatchIn(text)) {
                            violations += "CJK character in default English string '$name' (${file.relativeTo(repoRoot).path}): $text"
                        }
                    }
                }
            }

            parseFiles(enFiles, enEntries, checkNoCjk = true)
            parseFiles(zhFiles, zhEntries, checkNoCjk = false)

            val missingInZh = enEntries.keys - zhEntries.keys
            val missingInEn = zhEntries.keys - enEntries.keys
            for (k in missingInZh.sorted()) {
                violations += "Missing zh-rCN translation for '$k' in $relResDir"
            }
            for (k in missingInEn.sorted()) {
                violations += "Missing default English string for '$k' in $relResDir"
            }
        }

        assertTrue(
            "Bilingual XML resource purity violations (${violations.size}):\n" +
                violations.take(30).joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun appAndUiServiceModulesContainZeroHardcodedCjkStringLiterals() {
        val repoRoot = resolveRepoRoot()
        val sourceRoots = listOf(
            "app/src/main/kotlin",
            "core/designsystem-am/src/main/kotlin",
            "core/miniplayer/src/main/kotlin",
            "core/lyrics-ui/src/main/kotlin",
            "core/playback/src/main/kotlin",
        ).map { File(repoRoot, it) }.filter { it.isDirectory }

        val violations = mutableListOf<String>()
        for (srcRoot in sourceRoots) {
            srcRoot.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    val relPath = file.relativeTo(repoRoot).path
                    var inBlockComment = false
                    file.readLines().forEachIndexed { idx, rawLine ->
                        val trimmed = rawLine.trim()
                        if (inBlockComment) {
                            if (trimmed.contains("*/")) inBlockComment = false
                            return@forEachIndexed
                        }
                        if (trimmed.startsWith("/*")) {
                            if (!trimmed.contains("*/")) inBlockComment = true
                            return@forEachIndexed
                        }
                        if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                        if (trimmed.startsWith("Log.") || trimmed.contains("DebugEventRecorder.log(")) {
                            return@forEachIndexed
                        }
                        val codePart = rawLine.substringBefore("//")
                        if (!cjkStringLiteralRegex.containsMatchIn(codePart)) return@forEachIndexed
                        if (allowedProtocolConstants.any { codePart.contains(it) }) return@forEachIndexed
                        violations += "$relPath:${idx + 1}: ${trimmed.take(120)}"
                    }
                }
        }

        assertTrue(
            "Found hardcoded CJK string literals in production UI/service code (${violations.size}):\n" +
                violations.take(30).joinToString("\n"),
            violations.isEmpty(),
        )
    }
}
