package com.amplayer.navidrome.core.pluginruntime.verifier

import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunStatus
import java.io.File
import kotlin.system.exitProcess

/**
 * CLI entry point invoked by
 * `./gradlew :core:plugin-runtime:testPluginContract -PpluginFile=<path>`.
 *
 * Executes offline contract tests in the real JVM QuickJS sandbox, optionally writes the shared
 * `:core:source` `PluginTestRunReport` JSON to `--output-report`, and exits non-zero when any
 * contract step fails.
 */
object PluginContractTestCli {

    internal data class ParsedArgs(
        val pluginPath: String,
        val hostVersion: String,
        val language: String,
        val outputReportPath: String?,
        val jsonOutput: Boolean,
    )

    internal fun parseArgs(args: Array<String>): ParsedArgs? {
        if (args.isEmpty()) return null
        var pluginPath: String? = null
        var hostVersion = PluginContractTestRunner.DEFAULT_HOST_VERSION
        var language = "en"
        var outputReportPath: String? = null
        var jsonOutput = false
        var i = 0
        while (i < args.size) {
            when (args[i]) {
                "--host-version" -> {
                    hostVersion = args.getOrNull(i + 1)?.trim()?.takeIf { it.isNotEmpty() } ?: hostVersion
                    i += 2
                }
                "--lang" -> {
                    language = args.getOrNull(i + 1)?.trim()?.takeIf { it.isNotEmpty() } ?: language
                    i += 2
                }
                "--output-report" -> {
                    outputReportPath = args.getOrNull(i + 1)?.trim()?.takeIf { it.isNotEmpty() }
                    i += 2
                }
                "--json" -> {
                    jsonOutput = true
                    i += 1
                }
                else -> {
                    if (pluginPath == null) pluginPath = args[i]
                    i += 1
                }
            }
        }
        val resolvedPlugin = pluginPath ?: return null
        return ParsedArgs(
            pluginPath = resolvedPlugin,
            hostVersion = hostVersion,
            language = language,
            outputReportPath = outputReportPath,
            jsonOutput = jsonOutput,
        )
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val parsed = parseArgs(args) ?: run {
            System.err.println(
                "Usage: PluginContractTestCli <plugin.js|plugin.zip|plugin-dir> [--host-version <ver>] [--lang <lang>] [--output-report <file>] [--json]",
            )
            exitProcess(2)
        }
        val report = PluginContractTestRunner.runFile(
            file = File(parsed.pluginPath),
            hostVersion = parsed.hostVersion,
            language = parsed.language,
        )
        val reportJson = PluginContractTestRunner.encodeReportJson(report, pretty = true)
        parsed.outputReportPath?.let { rawOut ->
            val outFile = File(rawOut)
            outFile.parentFile?.let { parent -> if (!parent.exists()) parent.mkdirs() }
            outFile.writeText(reportJson + "\n", Charsets.UTF_8)
        }
        if (parsed.jsonOutput) {
            println(reportJson)
        } else {
            println(PluginContractTestRunner.formatTextSummary(report))
            parsed.outputReportPath?.let { println("Report JSON    : ${File(it).absolutePath}") }
        }
        if (report.status != PluginTestRunStatus.SUCCEEDED) {
            exitProcess(1)
        }
    }
}
