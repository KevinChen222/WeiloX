package com.amplayer.navidrome.core.pluginruntime.verifier

import java.io.File
import kotlin.system.exitProcess
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject

/**
 * CLI entry point invoked by `./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=<path>`.
 * Accepts `.js`, `.zip`, `.wlxplugin`, or an unpacked modular plugin directory, with optional
 * `--json` output and captured `console.*` diagnostics.
 */
object PluginScriptVerifierCli {

    internal data class ParsedVerifierArgs(
        val pluginPath: String,
        val hostVersion: String,
        val language: String,
        val jsonOutput: Boolean,
    )

    internal fun parseArgs(args: Array<String>): ParsedVerifierArgs? {
        if (args.isEmpty()) return null
        var pluginPath: String? = null
        var hostVersion = PluginScriptVerifier.DEFAULT_HOST_VERSION
        var language = "en"
        var jsonOutput = false
        var i = 0
        while (i < args.size) {
            when (args[i]) {
                "--host-version" -> {
                    hostVersion = args.getOrNull(i + 1)?.trim()?.takeIf { it.isNotEmpty() } ?: hostVersion
                    i += 2
                }
                "--lang" -> {
                    language = args.getOrNull(i + 1) ?: language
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
        val targetPath = pluginPath ?: return null
        return ParsedVerifierArgs(
            pluginPath = targetPath,
            hostVersion = hostVersion,
            language = language,
            jsonOutput = jsonOutput,
        )
    }

    internal fun renderOutput(report: PluginVerificationReport, jsonOutput: Boolean): String =
        if (jsonOutput) report.formatJson(pretty = true) else report.formatText()

    @JvmStatic
    fun main(args: Array<String>) {
        val parsed = parseArgs(args) ?: run {
            System.err.println(
                "Usage: PluginScriptVerifierCli <plugin.js|plugin.zip|plugin-dir> [--host-version <ver>] [--lang <lang>] [--json]",
            )
            exitProcess(2)
        }
        val report = PluginScriptVerifier.verifyFile(
            file = File(parsed.pluginPath),
            hostVersion = parsed.hostVersion,
            language = parsed.language,
        )
        println(renderOutput(report, parsed.jsonOutput))
        if (!report.passed) {
            exitProcess(1)
        }
    }
}

/**
 * CLI entry point invoked by
 * `./gradlew :core:plugin-runtime:packPluginZip -PpluginDir=<dir> -PoutputZip=<zip>`.
 */
object PluginZipPackerCli {

    private val prettyJson = Json { prettyPrint = true; encodeDefaults = true }

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size < 2) {
            System.err.println(
                "Usage: PluginZipPackerCli <plugin-dir> <output.zip> [--host-version <ver>] [--lang <lang>] [--json]",
            )
            exitProcess(2)
        }
        val positional = ArrayList<String>(2)
        var hostVersion = PluginScriptVerifier.DEFAULT_HOST_VERSION
        var language = "en"
        var jsonOutput = false
        var i = 0
        while (i < args.size) {
            when (args[i]) {
                "--host-version" -> {
                    hostVersion = args.getOrNull(i + 1)?.trim()?.takeIf { it.isNotEmpty() } ?: hostVersion
                    i += 2
                }
                "--lang" -> {
                    language = args.getOrNull(i + 1) ?: language
                    i += 2
                }
                "--json" -> {
                    jsonOutput = true
                    i += 1
                }
                else -> {
                    positional.add(args[i])
                    i += 1
                }
            }
        }
        if (positional.size < 2) {
            System.err.println("Missing <plugin-dir> or <output.zip> argument")
            exitProcess(2)
        }
        val pluginDir = File(positional[0])
        val outputZip = File(positional[1])
        try {
            val (report, extracted) = PluginScriptVerifier.packDirectoryToZip(
                pluginDir = pluginDir,
                outputZip = outputZip,
                hostVersion = hostVersion,
                language = language,
            )
            if (jsonOutput) {
                val baseObj = prettyJson.parseToJsonElement(report.formatJson(pretty = false)).jsonObject
                val enriched = buildJsonObject {
                    for ((k, v) in baseObj) put(k, v)
                    put("packedZipPath", JsonPrimitive(outputZip.absolutePath))
                    put("archiveBytes", JsonPrimitive(extracted.rawZipBytes.size))
                    put("archiveFileCount", JsonPrimitive(extracted.fileCount))
                }
                println(prettyJson.encodeToString(JsonObject.serializer(), enriched))
            } else {
                println(report.formatText())
                println("Packed ZIP  : ${outputZip.absolutePath}")
                println("Archive Size: ${extracted.rawZipBytes.size} bytes (${extracted.fileCount} files)")
            }
        } catch (t: Throwable) {
            System.err.println("Failed to pack plugin ZIP: ${t.message ?: t::class.java.simpleName}")
            exitProcess(1)
        }
    }
}
