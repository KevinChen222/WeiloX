package com.amplayer.navidrome.core.pluginruntime.verifier

import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginPackageFormat
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/**
 * Structured audit report produced by [PluginScriptVerifier] after running real JVM QuickJS
 * inspection on a single-file `.js` script, `.zip`/`.wlxplugin` package, or unpacked directory.
 */
data class PluginVerificationReport(
    val passed: Boolean,
    val filePath: String? = null,
    val hostVersion: String = MusicFreePluginAdapter.DEFAULT_HOST_VERSION,
    val hostVersionCompatible: Boolean = true,
    val preview: PluginPreviewInfo? = null,
    val errors: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val enabledCapabilities: List<String> = emptyList(),
    val consoleLogs: List<String> = emptyList(),
) {
    fun formatText(): String = buildString {
        appendLine("=== WeiloX Plugin Verifier ===")
        filePath?.let { appendLine("Target      : $it") }
        appendLine("Host Version: $hostVersion")
        val p = preview
        if (p != null) {
            appendLine("Plugin ID   : ${p.pluginId}")
            appendLine("Kind        : ${p.kind.name}")
            val formatLabel = if (p.packageFormat == PluginPackageFormat.ZIP_PACKAGE) {
                "ZIP_PACKAGE (${p.packageFileCount} files)"
            } else {
                "SINGLE_JS"
            }
            appendLine("Format      : $formatLabel")
            if (p.packageFormat == PluginPackageFormat.ZIP_PACKAGE) {
                appendLine("Icon        : ${if (!p.iconBase64.isNullOrBlank()) "bundled" else "(none)"}")
            }
            appendLine("Name        : ${p.name}")
            appendLine("Version     : ${p.version ?: "(unspecified)"}")
            appendLine("Author      : ${p.author ?: "(unspecified)"}")
            appendLine("Min Host    : ${p.minHostVersion ?: "(any)"} (${if (hostVersionCompatible) "COMPATIBLE" else "INCOMPATIBLE"})")
            appendLine("SHA-256     : ${p.sha256Digest}")
            appendLine(
                "Network     : allowedHosts=${p.networkPolicy.allowedHosts.ifEmpty { listOf("(unrestricted public)") }}, " +
                    "allowPrivateNetwork=${p.networkPolicy.allowPrivateNetwork}",
            )
            appendLine("Domains     : ${p.declaredDomains.ifEmpty { listOf("(none detected)") }}")
            appendLine(
                "ReqPolicy   : maxConcurrent=${p.requestPolicy.effectiveMaxConcurrentRequests}, " +
                    "minIntervalMs=${p.requestPolicy.effectiveMinRequestIntervalMs}, " +
                    "respectRetryAfter=${p.requestPolicy.respectRetryAfter}, " +
                    "allowPreload=${p.requestPolicy.allowPreload ?: "default"}, " +
                    "allowDownload=${p.requestPolicy.allowDownload ?: "default"}, " +
                    "audioByteCache=${p.defaultAudioByteCachePolicy.name}",
            )
            appendLine(
                "ScrobblePol : timing=${p.scrobblePolicy.submissionTiming.wireKey}, " +
                    "nowPlaying=${p.scrobblePolicy.supportsNowPlaying}, " +
                    "maxBatch=${p.scrobblePolicy.effectiveMaxBatchSize}, " +
                    "minSec=${p.scrobblePolicy.effectiveMinListenSeconds}, " +
                    "minRatio=${p.scrobblePolicy.effectiveMinListenRatio}, " +
                    "podcastProgress=${p.scrobblePolicy.supportsPodcastProgress} (${p.scrobblePolicy.effectivePodcastProgressIntervalSec}s), " +
                    "requiresAuth=${p.scrobblePolicy.requiresAuth}",
            )
            appendLine("ReqHeaders  : ${p.requestHeaders.size} validated rule(s)")
            for ((idx, rule) in p.requestHeaders.withIndex()) {
                appendLine("  [$idx] kinds=${rule.kinds.map { it.wireKey }} hosts=${rule.hosts} headers=${rule.headers.keys}")
            }
            appendLine(
                "Auth        : userVariables=${p.authSpec.userVariables.size} " +
                    "(types=${p.authSpec.userVariables.map { "${it.key}:${it.effectiveType.wireKey}" }}), " +
                    "webAuth=${p.authSpec.hasWebAuth}, qrAuth=${p.authSpec.hasQrAuth}, " +
                    "status=${p.authSpec.supportsAuthStatus}, logout=${p.authSpec.supportsLogout}",
            )
            if (p.kind == PluginKind.PRIMARY) {
                appendLine("SearchTypes : ${p.supportedSearchTypes.map { it.musicFreeKey }}")
                if (p.customSearchTabs.isNotEmpty()) {
                    appendLine("CustomSearch: ${p.customSearchTabs.map { "${it.id}(${it.itemType.wireValue})" }}")
                }
                if (p.librarySections.isNotEmpty()) {
                    appendLine("LibSections : ${p.librarySections.map { "${it.id}(${it.itemType.wireValue})" }}")
                }
                if (p.hiddenLibraryCategories.isNotEmpty()) {
                    appendLine("HiddenLib   : ${p.hiddenLibraryCategories}")
                }
                appendLine("Capabilities: ${enabledCapabilities.joinToString(", ").ifEmpty { "(none)" }}")
            } else {
                appendLine("LX Sources  : ${p.lxEnhancerInfo?.supportedSourceKeys.orEmpty()}")
            }
        }
        if (consoleLogs.isNotEmpty()) {
            appendLine("ConsoleLogs (${consoleLogs.size}):")
            consoleLogs.forEach { appendLine("  [LOG]  $it") }
        }
        if (warnings.isNotEmpty()) {
            appendLine("Warnings (${warnings.size}):")
            warnings.forEach { appendLine("  [WARN] $it") }
        }
        if (errors.isNotEmpty()) {
            appendLine("Errors (${errors.size}):")
            errors.forEach { appendLine("  [ERR]  $it") }
        }
        appendLine("Result      : ${if (passed) "PASS" else "FAIL"}")
    }

    fun formatJson(pretty: Boolean = true): String {
        val jsonObj = buildJsonObject {
            put("passed", JsonPrimitive(passed))
            put("filePath", filePath?.let(::JsonPrimitive) ?: JsonNull)
            put("hostVersion", JsonPrimitive(hostVersion))
            put("hostVersionCompatible", JsonPrimitive(hostVersionCompatible))
            put(
                "preview",
                preview?.let { p ->
                    buildJsonObject {
                        put("pluginId", JsonPrimitive(p.pluginId))
                        put("kind", JsonPrimitive(p.kind.name))
                        put("packageFormat", JsonPrimitive(p.packageFormat.name))
                        put("packageFileCount", JsonPrimitive(p.packageFileCount))
                        put("name", JsonPrimitive(p.name))
                        put("version", p.version?.let(::JsonPrimitive) ?: JsonNull)
                        put("author", p.author?.let(::JsonPrimitive) ?: JsonNull)
                        put("minHostVersion", p.minHostVersion?.let(::JsonPrimitive) ?: JsonNull)
                        put("sha256Digest", JsonPrimitive(p.sha256Digest))
                        put(
                            "declaredDomains",
                            buildJsonArray { p.declaredDomains.forEach { add(JsonPrimitive(it)) } },
                        )
                        put(
                            "allowedHosts",
                            buildJsonArray { p.networkPolicy.allowedHosts.forEach { add(JsonPrimitive(it)) } },
                        )
                        put("allowPrivateNetwork", JsonPrimitive(p.networkPolicy.allowPrivateNetwork))
                        put(
                            "scrobblePolicy",
                            buildJsonObject {
                                put("supportsNowPlaying", JsonPrimitive(p.scrobblePolicy.supportsNowPlaying))
                                put("submissionTiming", JsonPrimitive(p.scrobblePolicy.submissionTiming.wireKey))
                                put("maxBatchSize", JsonPrimitive(p.scrobblePolicy.effectiveMaxBatchSize))
                                put("minListenSeconds", JsonPrimitive(p.scrobblePolicy.effectiveMinListenSeconds))
                                put("minListenRatio", JsonPrimitive(p.scrobblePolicy.effectiveMinListenRatio))
                                put("supportsPodcastProgress", JsonPrimitive(p.scrobblePolicy.supportsPodcastProgress))
                                put("podcastProgressIntervalSec", JsonPrimitive(p.scrobblePolicy.effectivePodcastProgressIntervalSec))
                                put("requiresAuth", JsonPrimitive(p.scrobblePolicy.requiresAuth))
                            },
                        )
                    }
                } ?: JsonNull,
            )
            put("enabledCapabilities", buildJsonArray { enabledCapabilities.forEach { add(JsonPrimitive(it)) } })
            put("consoleLogs", buildJsonArray { consoleLogs.forEach { add(JsonPrimitive(it)) } })
            put("warnings", buildJsonArray { warnings.forEach { add(JsonPrimitive(it)) } })
            put("errors", buildJsonArray { errors.forEach { add(JsonPrimitive(it)) } })
        }
        val serializer = if (pretty) prettyJson else compactJson
        return serializer.encodeToString(JsonObject.serializer(), jsonObj)
    }

    private companion object {
        val prettyJson = Json { prettyPrint = true; encodeDefaults = true }
        val compactJson = Json { prettyPrint = false; encodeDefaults = true }
    }
}
