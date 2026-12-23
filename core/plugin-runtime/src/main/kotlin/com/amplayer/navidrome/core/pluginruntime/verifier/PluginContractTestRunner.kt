package com.amplayer.navidrome.core.pluginruntime.verifier

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.pluginruntime.GeneratedPluginHostBuildInfo
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.str
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.amplayer.navidrome.core.pluginruntime.pkg.ExtractedPluginPackage
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginEvalMode
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalRequest
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogLimits
import com.amplayer.navidrome.core.pluginruntime.testing.DefaultPluginRuntimeTestBridge
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunReport
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestStepStatus
import java.io.File
import java.util.Locale
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Offline, hermetic JVM contract test runner executing a plugin (`.js`, `.zip`/`.wlxplugin`, or
 * unpacked directory) inside the real QuickJS sandbox and emitting the exact shared `:core:source`
 * [PluginTestRunReport] JSON schema used by on-device `:core:automation` runs.
 */
object PluginContractTestRunner {

    const val DEFAULT_HOST_VERSION: String = GeneratedPluginHostBuildInfo.HOST_VERSION_NAME
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val compactJson = Json { encodeDefaults = true }
    private val prettyJson = Json { prettyPrint = true; encodeDefaults = true }

    fun runFile(
        file: File,
        hostVersion: String = DEFAULT_HOST_VERSION,
        language: String = "en",
    ): PluginTestRunReport {
        val effectiveHostVersion = hostVersion.trim().ifEmpty { DEFAULT_HOST_VERSION }
        val startedAt = System.currentTimeMillis()
        if (!file.exists()) {
            return PluginContractReportBuilder.buildFailureReport(
                pluginId = file.name.ifBlank { "unknown" },
                hostVersion = effectiveHostVersion,
                startedAtMs = startedAt,
                failedStage = "load_plugin",
                errorMessage = "Plugin file or directory does not exist: ${file.absolutePath}",
                rootCause = PluginTestRootCauseCategory.MANIFEST_ERROR,
            )
        }
        if (file.isDirectory) {
            return runDirectory(file, effectiveHostVersion, language)
        }
        val rawBytes = runCatching { file.readBytes() }.getOrElse { err ->
            return PluginContractReportBuilder.buildFailureReport(
                pluginId = file.name.ifBlank { "unknown" },
                hostVersion = effectiveHostVersion,
                startedAtMs = startedAt,
                failedStage = "read_plugin",
                errorMessage = "Failed to read plugin file: ${err.message ?: err.javaClass.simpleName}",
                rootCause = PluginTestRootCauseCategory.MANIFEST_ERROR,
            )
        }
        val lower = file.name.lowercase(Locale.ROOT)
        return if (PluginZipExtractor.isZipBytes(rawBytes) || lower.endsWith(".zip") || lower.endsWith(".wlxplugin")) {
            runPackageBytes(rawBytes, effectiveHostVersion, language)
        } else {
            runSource(rawBytes.toString(Charsets.UTF_8), effectiveHostVersion, language)
        }
    }

    fun runDirectory(
        dir: File,
        hostVersion: String = DEFAULT_HOST_VERSION,
        language: String = "en",
    ): PluginTestRunReport {
        val effectiveHostVersion = hostVersion.trim().ifEmpty { DEFAULT_HOST_VERSION }
        val startedAt = System.currentTimeMillis()
        val extracted = runCatching { PluginZipExtractor.extractFromDirectory(dir) }.getOrElse { err ->
            return PluginContractReportBuilder.buildFailureReport(
                pluginId = dir.name.ifBlank { "unknown" },
                hostVersion = effectiveHostVersion,
                startedAtMs = startedAt,
                failedStage = "extract_package",
                errorMessage = "Package validation failed: ${err.message ?: err.javaClass.simpleName}",
                rootCause = PluginTestRootCauseCategory.MANIFEST_ERROR,
            )
        }
        return runExtractedPackage(extracted, effectiveHostVersion, language, startedAt)
    }

    fun runPackageBytes(
        rawZipBytes: ByteArray,
        hostVersion: String = DEFAULT_HOST_VERSION,
        language: String = "en",
    ): PluginTestRunReport {
        val effectiveHostVersion = hostVersion.trim().ifEmpty { DEFAULT_HOST_VERSION }
        val startedAt = System.currentTimeMillis()
        val extracted = runCatching { PluginZipExtractor.extractFromZipBytes(rawZipBytes) }.getOrElse { err ->
            return PluginContractReportBuilder.buildFailureReport(
                pluginId = "zip_package",
                hostVersion = effectiveHostVersion,
                startedAtMs = startedAt,
                failedStage = "extract_package",
                errorMessage = "Package extraction failed: ${err.message ?: err.javaClass.simpleName}",
                rootCause = PluginTestRootCauseCategory.MANIFEST_ERROR,
            )
        }
        return runExtractedPackage(extracted, effectiveHostVersion, language, startedAt)
    }

    fun runSource(
        sourceCode: String,
        hostVersion: String = DEFAULT_HOST_VERSION,
        language: String = "en",
    ): PluginTestRunReport {
        val effectiveHostVersion = hostVersion.trim().ifEmpty { DEFAULT_HOST_VERSION }
        val startedAt = System.currentTimeMillis()
        if (sourceCode.isBlank()) {
            return PluginContractReportBuilder.buildFailureReport(
                pluginId = "script",
                hostVersion = effectiveHostVersion,
                startedAtMs = startedAt,
                failedStage = "load_script",
                errorMessage = "Plugin script source code is empty",
                rootCause = PluginTestRootCauseCategory.MANIFEST_ERROR,
            )
        }
        val offlineProxy = OfflineContractHttpProxy()
        val engine = InProcessQuickJsEngine(offlineProxy)
        val adapter = MusicFreePluginAdapter(
            jsEngine = engine,
            hostVersionProvider = { effectiveHostVersion },
            languageProvider = { language },
        )
        return try {
            val audit = runBlocking {
                adapter.inspectScriptWithAudit(sourceCode, srcUrl = null, enforceMinHostVersion = false)
            }
            val exports = runBlocking {
                extractActualExports(engine, sourceCode, null, emptyMap(), null, language)
            }
            PluginContractReportBuilder.buildContractReport(
                audit, exports, effectiveHostVersion, offlineProxy.attemptedUrls, startedAt,
            )
        } catch (t: Throwable) {
            PluginContractReportBuilder.buildFailureReport(
                pluginId = "script",
                hostVersion = effectiveHostVersion,
                startedAtMs = startedAt,
                failedStage = "sandbox_inspect",
                errorMessage = "Sandbox inspection failed: ${t.message ?: t.javaClass.simpleName}",
                rootCause = PluginTestRootCauseCategory.JS_SYNTAX_OR_RUNTIME_ERROR,
            )
        } finally {
            engine.close()
        }
    }

    fun encodeReportJson(report: PluginTestRunReport, pretty: Boolean = true): String =
        (if (pretty) prettyJson else compactJson).encodeToString(PluginTestRunReport.serializer(), report.sanitized())

    fun formatTextSummary(report: PluginTestRunReport): String = buildString {
        appendLine("WeiloX Offline Plugin Contract Report")
        appendLine("=====================================")
        appendLine("Status         : ${report.status.name}")
        appendLine("Plugin         : ${report.pluginName ?: report.pluginId} (${report.pluginId})")
        report.pluginVersion?.let { appendLine("Version        : $it") }
        report.contentSha256?.let { appendLine("Content SHA256 : $it") }
        report.hostVersion?.let { appendLine("Host Version   : $it") }
        appendLine("Steps          : total=${report.totalSteps}, passed=${report.passedSteps}, failed=${report.failedSteps}, skipped=${report.skippedSteps}")
        val failed = report.steps.filter { it.status == PluginTestStepStatus.FAILED }
        if (failed.isNotEmpty()) {
            appendLine("Failures (${failed.size}):")
            for (step in failed) {
                appendLine("  - [${step.caseId}] ${step.actual ?: step.failedStage ?: "failed"}")
            }
        }
    }

    private fun runExtractedPackage(
        extracted: ExtractedPluginPackage,
        hostVersion: String,
        language: String,
        startedAtMs: Long,
    ): PluginTestRunReport {
        val offlineProxy = OfflineContractHttpProxy()
        val engine = InProcessQuickJsEngine(offlineProxy)
        val adapter = MusicFreePluginAdapter(
            jsEngine = engine,
            hostVersionProvider = { hostVersion },
            languageProvider = { language },
        )
        return try {
            val audit = runBlocking {
                adapter.inspectPackageWithAudit(extracted, srcUrl = null, enforceMinHostVersion = false)
            }
            val entryCode = extracted.modules.getValue(extracted.entryModulePath)
            val localesJson = MusicFreePluginAdapter.encodeLocalesJson(extracted.locales)
            val exports = runBlocking {
                extractActualExports(engine, entryCode, extracted.entryModulePath, extracted.modules, localesJson, language)
            }
            PluginContractReportBuilder.buildContractReport(
                audit, exports, hostVersion, offlineProxy.attemptedUrls, startedAtMs,
            )
        } catch (t: Throwable) {
            PluginContractReportBuilder.buildFailureReport(
                pluginId = extracted.manifest.normalizedId ?: extracted.manifest.name,
                hostVersion = hostVersion,
                startedAtMs = startedAtMs,
                failedStage = "sandbox_inspect",
                errorMessage = "Sandbox inspection failed: ${t.message ?: t.javaClass.simpleName}",
                rootCause = PluginTestRootCauseCategory.JS_SYNTAX_OR_RUNTIME_ERROR,
            )
        } finally {
            engine.close()
        }
    }

    private suspend fun extractActualExports(
        engine: InProcessQuickJsEngine,
        entryCode: String,
        entryModulePath: String?,
        packageModules: Map<String, String>,
        localesJson: String?,
        language: String,
    ): ActualPluginExports {
        val header = LxEnhancerAdapter.parseHeader(entryCode)
        val eval = engine.evaluate(
            PluginJsEvalRequest(
                pluginId = "offline_contract_inspect",
                mode = PluginEvalMode.INSPECT_PLUGIN,
                scriptCode = entryCode,
                language = language,
                entryModulePath = entryModulePath,
                packageModules = packageModules,
                packageLocalesJson = localesJson,
                lxScriptInfoJson = """{"name":"${header.name.orEmpty().replace("\"", "\\\"")}","version":"${header.version.orEmpty()}"}""",
                limits = PluginWatchdogLimits(),
            ),
        )
        if (!eval.ok || eval.resultJson.isNullOrBlank()) {
            return ActualPluginExports(emptySet(), emptySet(), false)
        }
        val root = runSuspendCatching { json.parseToJsonElement(eval.resultJson).jsonObject }.getOrNull()
            ?: return ActualPluginExports(emptySet(), emptySet(), false)
        val format = root.str("format") ?: "MUSICFREE"
        if (format == "LX_ENHANCER") {
            val hasHandler = root["hasRequestHandler"]?.jsonPrimitive?.booleanOrNull == true
            val actions = LinkedHashSet<String>()
            val sourcesObj = (root["lxInited"] as? JsonObject)?.get("sources") as? JsonObject
            var explicit = false
            sourcesObj?.values?.forEach { elem ->
                val rawActions = (elem as? JsonObject)?.get("actions") as? JsonArray ?: return@forEach
                explicit = true
                rawActions.forEach { actionElem ->
                    when (actionElem.jsonPrimitive.contentOrNull?.trim()?.lowercase(Locale.ROOT)) {
                        "musicurl" -> actions.add(DefaultPluginRuntimeTestBridge.LX_ACTION_MUSIC_URL)
                        "lyric" -> actions.add(DefaultPluginRuntimeTestBridge.LX_ACTION_LYRIC)
                    }
                }
            }
            if (!explicit && hasHandler) actions.add(DefaultPluginRuntimeTestBridge.LX_ACTION_MUSIC_URL)
            return ActualPluginExports(emptySet(), actions, hasHandler)
        }
        val methods = LinkedHashSet<String>()
        (root["methods"] as? JsonArray)?.forEach { elem ->
            elem.jsonPrimitive.contentOrNull?.takeIf { it.isNotBlank() }?.let(methods::add)
        }
        if (root["qrAuth"] is JsonObject) {
            methods.add(DefaultPluginRuntimeTestBridge.HOOK_QR_CREATE)
            methods.add(DefaultPluginRuntimeTestBridge.HOOK_QR_POLL)
        }
        return ActualPluginExports(methods, emptySet(), false)
    }

    private class OfflineContractHttpProxy : PluginHttpProxy {
        val attemptedUrls = java.util.Collections.synchronizedList(mutableListOf<String>())

        override suspend fun execute(request: PluginHttpRequest): PluginHttpResponse {
            attemptedUrls.add(request.url)
            return PluginHttpResponse(
                status = 0,
                url = request.url,
                error = "Outbound network requests are disabled during offline contract testing",
            )
        }

        override fun cancelRequest(requestId: String) = Unit
        override fun cancelPlugin(pluginId: String) = Unit
        override fun cancelAll() = Unit
    }
}
