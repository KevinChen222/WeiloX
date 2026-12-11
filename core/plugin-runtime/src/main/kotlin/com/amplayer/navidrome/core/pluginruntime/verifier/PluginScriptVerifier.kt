package com.amplayer.navidrome.core.pluginruntime.verifier

import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.source.HostAllowlistMatcher
import com.amplayer.navidrome.core.source.PluginHostVersionComparator
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.SourceCapabilities
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlin.system.exitProcess

/**
 * Structured audit report produced by [PluginScriptVerifier] after running real JVM QuickJS
 * inspection on a plugin script.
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
) {
    fun formatText(): String = buildString {
        appendLine("=== WeiloX Plugin Script Verifier ===")
        filePath?.let { appendLine("File        : $it") }
        appendLine("Host Version: $hostVersion")
        val p = preview
        if (p != null) {
            appendLine("Plugin ID   : ${p.pluginId}")
            appendLine("Kind        : ${p.kind.name}")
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
                appendLine("Capabilities: ${enabledCapabilities.joinToString(", ").ifEmpty { "(none)" }}")
            } else {
                appendLine("LX Sources  : ${p.lxEnhancerInfo?.supportedSourceKeys.orEmpty()}")
            }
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
}

/**
 * Offline, hermetic verifier that executes a WeiloX MusicFree or LX plugin script inside the real
 * JVM QuickJS sandbox and audits its metadata, capabilities, domains, `networkPolicy`,
 * `requestHeaders`, `requestPolicy`, and `minHostVersion` compatibility.
 */
object PluginScriptVerifier {

    private const val LARGE_SCRIPT_WARNING_BYTES = 2 * 1024 * 1024

    fun verifyFile(
        file: File,
        hostVersion: String = MusicFreePluginAdapter.DEFAULT_HOST_VERSION,
        language: String = "en",
    ): PluginVerificationReport {
        if (!file.isFile) {
            return PluginVerificationReport(
                passed = false,
                filePath = file.absolutePath,
                hostVersion = hostVersion,
                errors = listOf("Plugin script file does not exist: ${file.absolutePath}"),
            )
        }
        val sourceCode = runCatching { file.readText(Charsets.UTF_8) }.getOrElse { err ->
            return PluginVerificationReport(
                passed = false,
                filePath = file.absolutePath,
                hostVersion = hostVersion,
                errors = listOf("Failed to read plugin file: ${err.message ?: err::class.java.simpleName}"),
            )
        }
        return verifySource(
            sourceCode = sourceCode,
            hostVersion = hostVersion,
            language = language,
            filePath = file.absolutePath,
        )
    }

    fun verifySource(
        sourceCode: String,
        hostVersion: String = MusicFreePluginAdapter.DEFAULT_HOST_VERSION,
        language: String = "en",
        filePath: String? = null,
    ): PluginVerificationReport {
        val errors = ArrayList<String>()
        val warnings = ArrayList<String>()

        if (sourceCode.isBlank()) {
            return PluginVerificationReport(
                passed = false,
                filePath = filePath,
                hostVersion = hostVersion,
                errors = listOf("Plugin script source code is empty"),
            )
        }
        val sizeBytes = sourceCode.toByteArray(Charsets.UTF_8).size
        if (sizeBytes > LARGE_SCRIPT_WARNING_BYTES) {
            warnings.add("Plugin script is large (${sizeBytes / 1024} KiB); consider keeping scripts compact for fast sandbox startup")
        }

        val offlineProxy = OfflineInspectHttpProxy()
        val engine = InProcessQuickJsEngine(offlineProxy)
        val adapter = MusicFreePluginAdapter(
            jsEngine = engine,
            hostVersionProvider = { hostVersion },
            languageProvider = { language },
        )

        val preview: PluginPreviewInfo = try {
            runBlocking {
                adapter.inspectScript(
                    sourceCode = sourceCode,
                    srcUrl = null,
                    enforceMinHostVersion = false,
                )
            }
        } catch (t: Throwable) {
            return PluginVerificationReport(
                passed = false,
                filePath = filePath,
                hostVersion = hostVersion,
                errors = listOf("Sandbox inspection failed: ${t.message ?: t::class.java.simpleName}"),
            )
        } finally {
            engine.close()
        }

        if (offlineProxy.attemptedUrls.isNotEmpty()) {
            warnings.add(
                "Script attempted outbound HTTP during top-level inspection (blocked offline): " +
                    offlineProxy.attemptedUrls.distinct().joinToString(", "),
            )
        }

        warnings.addAll(preview.warnings)

        val hostCompatible = PluginHostVersionComparator.isHostCompatible(preview.minHostVersion, hostVersion)
        if (!hostCompatible) {
            errors.add(
                "Incompatible minHostVersion: script requires WeiloX >= ${preview.minHostVersion}, current host is $hostVersion",
            )
        }

        val netPolicy = preview.networkPolicy
        if (netPolicy.allowPrivateNetwork) {
            warnings.add("networkPolicy.allowPrivateNetwork is true (grants LAN/loopback access; user confirmation required on update)")
        }
        if (netPolicy.allowedHosts.isEmpty()) {
            warnings.add("networkPolicy.allowedHosts is not declared (runs in legacy public-internet compatibility mode; declaring explicit allowedHosts is recommended)")
        } else if (netPolicy.allowedHosts.any { it == "*" }) {
            warnings.add("networkPolicy.allowedHosts contains bare '*'; prefer explicit hostnames or '*.domain' patterns")
        } else {
            val uncoveredDomains = preview.declaredDomains.filterNot { domain ->
                HostAllowlistMatcher.matchesAnyPattern(domain, netPolicy.allowedHosts, allowWildcardAll = true)
            }
            if (uncoveredDomains.isNotEmpty()) {
                warnings.add(
                    "Declared domains not covered by networkPolicy.allowedHosts (requests to these hosts will be blocked at runtime): " +
                        uncoveredDomains.joinToString(", "),
                )
            }
        }

        val enabledCaps = summarizeCapabilities(preview.capabilities)
        return PluginVerificationReport(
            passed = errors.isEmpty(),
            filePath = filePath,
            hostVersion = hostVersion,
            hostVersionCompatible = hostCompatible,
            preview = preview,
            errors = errors,
            warnings = warnings.distinct(),
            enabledCapabilities = enabledCaps,
        )
    }

    private fun summarizeCapabilities(caps: SourceCapabilities): List<String> = buildList {
        if (caps.supportsSearch) add("search")
        if (caps.supportsSearchSuggestions) add("searchSuggestions")
        if (caps.supportsHomeFeed) add("homeFeed")
        if (caps.supportsTopLists) add("topLists")
        if (caps.supportsRecommendSheets) add("recommendSheets")
        if (caps.supportsLyrics) add("lyrics")
        if (caps.supportsStreamCache) add("streamCache")
        if (caps.supportsPreload) add("preload")
        if (caps.supportsDownload) add("download")
        if (caps.supportsImportLink) add("importLink")
        if (caps.supportsUserAuth) add("userAuth")
        if (caps.supportsUserPlaylists) add("userPlaylists")
        if (caps.supportsUserLikedSongs) add("userLikedSongs")
        if (caps.supportsUserSavedAlbums) add("userSavedAlbums")
        if (caps.supportsUserFollowedArtists) add("userFollowedArtists")
        if (caps.supportsUserRecentSongs) add("userRecentSongs")
        if (caps.supportsDailyRecommendSongs) add("dailyRecommendSongs")
        if (caps.supportsDailyRecommendPlaylists) add("dailyRecommendPlaylists")
        if (caps.supportsPersonalFm) add("personalFm")
        if (caps.supportsSongLikeMutation) add("songLikeMutation")
        if (caps.supportsCollectionSaveMutation) add("collectionSaveMutation")
        if (caps.supportsPlaylistCreate) add("playlistCreate")
        if (caps.supportsPlaylistEditTracks) add("playlistEditTracks")
        if (caps.supportsPlaylistRename) add("playlistRename")
        if (caps.supportsPlaylistReorder) add("playlistReorder")
        if (caps.supportsPlaylistDelete) add("playlistDelete")
        if (caps.supportsQualityCatalog) add("qualityCatalog")
    }

    private class OfflineInspectHttpProxy : PluginHttpProxy {
        val attemptedUrls = java.util.Collections.synchronizedList(mutableListOf<String>())

        override suspend fun execute(request: PluginHttpRequest): PluginHttpResponse {
            attemptedUrls.add(request.url)
            return PluginHttpResponse(
                status = 0,
                url = request.url,
                error = "Outbound network requests are disabled during offline plugin verification",
            )
        }

        override fun cancelRequest(requestId: String) = Unit
        override fun cancelPlugin(pluginId: String) = Unit
        override fun cancelAll() = Unit
    }
}

/**
 * CLI entry point invoked by `./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=<path>`.
 */
object PluginScriptVerifierCli {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.isEmpty()) {
            System.err.println("Usage: PluginScriptVerifierCli <plugin-file.js> [--host-version <ver>] [--lang <lang>]")
            exitProcess(2)
        }
        var pluginPath: String? = null
        var hostVersion = MusicFreePluginAdapter.DEFAULT_HOST_VERSION
        var language = "en"
        var i = 0
        while (i < args.size) {
            when (args[i]) {
                "--host-version" -> {
                    hostVersion = args.getOrNull(i + 1) ?: hostVersion
                    i += 2
                }
                "--lang" -> {
                    language = args.getOrNull(i + 1) ?: language
                    i += 2
                }
                else -> {
                    if (pluginPath == null) pluginPath = args[i]
                    i++
                }
            }
        }
        val targetPath = pluginPath ?: run {
            System.err.println("Missing plugin script file argument")
            exitProcess(2)
        }
        val report = PluginScriptVerifier.verifyFile(
            file = File(targetPath),
            hostVersion = hostVersion,
            language = language,
        )
        println(report.formatText())
        if (!report.passed) {
            exitProcess(1)
        }
    }
}
