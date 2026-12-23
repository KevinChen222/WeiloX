package com.amplayer.navidrome.core.pluginruntime.testing

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.PluginInspector
import com.amplayer.navidrome.core.pluginruntime.adapter.str
import com.amplayer.navidrome.core.pluginruntime.adapter.strList
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginEvalMode
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalRequest
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginScriptException
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogLimits
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Secret-free snapshot of an installed plugin's actual exported JavaScript hooks, LX enhancer
 * actions, manifest errors, warnings, and cache footprint.
 */
data class PluginRuntimeExportSnapshot(
    val exportedHooks: Set<String> = emptySet(),
    val lxEnhancerActions: Set<String> = emptySet(),
    val hostVersion: String,
    val cacheEntryCount: Int = 0,
    val manifestErrors: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
)

/**
 * Outcome returned when probing an installed LX Music v2.0+ enhancer action (`lx.musicUrl` or
 * `lx.lyric`) directly through [LxEnhancerAdapter].
 */
data class PluginLxActionProbeResult(
    val ok: Boolean,
    val resolvedStream: ResolvedStreamMedia? = null,
    val rawLyrics: PluginRawLyrics? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val httpStatus: Int? = null,
)

/**
 * Narrow read-only runtime bridge allowing `:app` plugin test SPIs to inspect actual exported
 * hooks, probe LX enhancer actions, and query user-variable presence without exposing raw secrets
 * or bloating core plugin manager classes.
 */
interface PluginRuntimeTestBridge {
    suspend fun inspectInstalledExports(plugin: InstalledPlugin): PluginRuntimeExportSnapshot

    suspend fun executeLxAction(
        enhancer: InstalledPlugin,
        action: String,
        song: Song,
        qualityTier: AudioQualityTier = AudioQualityTier.HIGH,
        sourceKeyOverride: String? = null,
    ): PluginLxActionProbeResult

    suspend fun userVariablePresence(plugin: InstalledPlugin): Map<String, Boolean>
}

class DefaultPluginRuntimeTestBridge(
    private val fileStore: PluginEncryptedFileStore,
    private val jsEngine: PluginJsEngine,
    private val lxEnhancerAdapter: LxEnhancerAdapter,
    private val userVariablesStore: PluginUserVariablesStore,
    private val snapshotCacheStore: PluginSnapshotCacheStore? = null,
    private val hostVersionProvider: () -> String = { MusicFreePluginAdapter.DEFAULT_HOST_VERSION },
    private val languageProvider: () -> String = { MusicFreePluginAdapter.currentHostLanguageTag() },
    private val limits: PluginWatchdogLimits = PluginWatchdogLimits(),
) : PluginRuntimeTestBridge {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    override suspend fun inspectInstalledExports(plugin: InstalledPlugin): PluginRuntimeExportSnapshot {
        val hostVersion = hostVersionProvider()
        val cacheCount = snapshotCacheStore?.countEntriesForPlugin(plugin.pluginId) ?: 0
        val loaded = PluginRuntimeTestBundleLoader.load(fileStore, json, plugin)
            ?: return PluginRuntimeExportSnapshot(
                hostVersion = hostVersion,
                cacheEntryCount = cacheCount,
                manifestErrors = listOf("Installed plugin script/package bundle not found on disk"),
            )

        val manifestErrors = ArrayList<String>(loaded.manifestErrors)
        val warnings = ArrayList<String>()
        val header = LxEnhancerAdapter.parseHeader(loaded.bundle.entryCode)
        val evalResult = runSuspendCatching {
            jsEngine.evaluate(
                PluginJsEvalRequest(
                    pluginId = "ptf_inspect_${plugin.pluginId}",
                    mode = PluginEvalMode.INSPECT_PLUGIN,
                    scriptCode = loaded.bundle.entryCode,
                    language = languageProvider(),
                    entryModulePath = loaded.bundle.entryModulePath,
                    packageModules = loaded.bundle.packageModules,
                    packageLocalesJson = loaded.bundle.packageLocalesJson,
                    lxScriptInfoJson = encodeLxMetaJson(
                        name = loaded.manifest?.name ?: header.name ?: plugin.name,
                        description = loaded.manifest?.description ?: header.description.orEmpty(),
                        version = loaded.manifest?.version ?: header.version ?: plugin.version.orEmpty(),
                        author = loaded.manifest?.author ?: header.author ?: plugin.author.orEmpty(),
                        homepage = loaded.manifest?.srcUrl ?: header.homepage ?: plugin.srcUrl.orEmpty(),
                    ),
                    limits = limits,
                    codeSha256 = loaded.bundle.effectiveCodeSha256,
                ),
            )
        }.getOrElse { err ->
            return PluginRuntimeExportSnapshot(
                hostVersion = hostVersion,
                cacheEntryCount = cacheCount,
                manifestErrors = manifestErrors + listOf(
                    "Sandbox inspection failed: ${err.message ?: err.javaClass.simpleName}",
                ),
            )
        }

        if (!evalResult.ok || evalResult.resultJson.isNullOrBlank()) {
            return PluginRuntimeExportSnapshot(
                hostVersion = hostVersion,
                cacheEntryCount = cacheCount,
                manifestErrors = manifestErrors + listOf(
                    evalResult.errorMessage ?: "Sandbox inspection returned empty result",
                ),
            )
        }

        val root = runSuspendCatching { json.parseToJsonElement(evalResult.resultJson).jsonObject }.getOrNull()
            ?: return PluginRuntimeExportSnapshot(
                hostVersion = hostVersion,
                cacheEntryCount = cacheCount,
                manifestErrors = manifestErrors + listOf("Sandbox inspection returned malformed JSON"),
            )

        val format = root.str("format") ?: "MUSICFREE"
        val isLx = plugin.kind == PluginKind.LX_ENHANCER || format == "LX_ENHANCER"
        if (isLx) {
            val hasRequestHandler = root["hasRequestHandler"]?.jsonPrimitive?.booleanOrNull == true
            val inited = root["lxInited"] as? JsonObject
            val lxActions = extractLxEnhancerActions(inited, hasRequestHandler)
            if (!hasRequestHandler) {
                warnings += "Script did not register an lx.on(EVENT_NAMES.request) handler"
            }
            return PluginRuntimeExportSnapshot(
                exportedHooks = emptySet(),
                lxEnhancerActions = lxActions,
                hostVersion = hostVersion,
                cacheEntryCount = cacheCount,
                manifestErrors = manifestErrors,
                warnings = warnings,
            )
        }

        val methods = LinkedHashSet<String>()
        (root["methods"] as? JsonArray)?.forEach { elem ->
            elem.jsonPrimitive.contentOrNull?.takeIf { it.isNotBlank() }?.let(methods::add)
        }
        if (root["qrAuth"] is JsonObject) {
            methods.add(HOOK_QR_CREATE)
            methods.add(HOOK_QR_POLL)
        } else if (loaded.manifest?.qrAuth != null) {
            warnings += "plugin.json declares qrAuth, but the entry module does not export qrAuth.createQr / pollQr"
        }

        val extAudit = PluginInspector.parseExtensionSpecs(
            rawLibrarySections = loaded.manifest?.librarySections
                ?: PluginInspector.parseRawLibrarySections(root["librarySections"] as? JsonArray),
            rawHiddenCategories = loaded.manifest?.hiddenLibraryCategories
                ?: root.strList("hiddenLibraryCategories"),
            rawCustomSearchTabs = loaded.manifest?.effectiveCustomSearchTabs
                ?: PluginInspector.parseRawCustomSearchTabs(root["customSearchTypes"] as? JsonArray),
        )
        manifestErrors.addAll(extAudit.errors)
        warnings.addAll(extAudit.warnings)

        return PluginRuntimeExportSnapshot(
            exportedHooks = methods,
            lxEnhancerActions = emptySet(),
            hostVersion = hostVersion,
            cacheEntryCount = cacheCount,
            manifestErrors = manifestErrors,
            warnings = warnings,
        )
    }

    override suspend fun executeLxAction(
        enhancer: InstalledPlugin,
        action: String,
        song: Song,
        qualityTier: AudioQualityTier,
        sourceKeyOverride: String?,
    ): PluginLxActionProbeResult {
        val lxInfo = enhancer.lxEnhancerInfo ?: return PluginLxActionProbeResult(
            ok = false,
            errorCode = "UNSUPPORTED",
            errorMessage = "Plugin '${enhancer.pluginId}' is not an LX enhancer",
        )
        val loaded = PluginRuntimeTestBundleLoader.load(fileStore, json, enhancer) ?: return PluginLxActionProbeResult(
            ok = false,
            errorCode = "UNAVAILABLE",
            errorMessage = "Installed LX enhancer script/package bundle not found on disk",
        )
        val normalizedAction = action.trim().lowercase(Locale.ROOT).removePrefix("lx.")
        val targetSong = applySourceKeyOverride(song, sourceKeyOverride)
        val userVariables = userVariablesStore.getVariables(enhancer.pluginId)

        return when (normalizedAction) {
            "musicurl" -> runSuspendCatching {
                lxEnhancerAdapter.resolveStream(
                    enhancerInfo = lxInfo,
                    scriptCode = loaded.bundle.entryCode,
                    song = targetSong,
                    qualityTier = qualityTier,
                    defaultAudioByteCachePolicy = enhancer.defaultAudioByteCachePolicy,
                    codeBundle = loaded.bundle,
                    userVariables = userVariables,
                )
            }.fold(
                onSuccess = { resolved ->
                    if (resolved != null) {
                        PluginLxActionProbeResult(ok = true, resolvedStream = resolved)
                    } else {
                        PluginLxActionProbeResult(
                            ok = false,
                            errorCode = "EMPTY_RESULT",
                            errorMessage = "lx.request(musicUrl) returned no playable stream",
                        )
                    }
                },
                onFailure = ::mapActionFailure,
            )
            "lyric" -> runSuspendCatching {
                lxEnhancerAdapter.fetchLyrics(
                    enhancerInfo = lxInfo,
                    scriptCode = loaded.bundle.entryCode,
                    song = targetSong,
                    codeBundle = loaded.bundle,
                    userVariables = userVariables,
                )
            }.fold(
                onSuccess = { rawLyrics ->
                    if (rawLyrics != null && !rawLyrics.isEmpty) {
                        PluginLxActionProbeResult(ok = true, rawLyrics = rawLyrics)
                    } else {
                        PluginLxActionProbeResult(
                            ok = false,
                            errorCode = "EMPTY_RESULT",
                            errorMessage = "lx.request(lyric) returned empty lyrics",
                        )
                    }
                },
                onFailure = ::mapActionFailure,
            )
            else -> PluginLxActionProbeResult(
                ok = false,
                errorCode = "UNSUPPORTED",
                errorMessage = "Unsupported LX enhancer action '$action'",
            )
        }
    }

    override suspend fun userVariablePresence(plugin: InstalledPlugin): Map<String, Boolean> {
        val stored = userVariablesStore.getVariables(plugin.pluginId)
        val out = LinkedHashMap<String, Boolean>()
        for (spec in plugin.authSpec.userVariables) {
            out[spec.key] = !stored[spec.key].isNullOrBlank()
        }
        for ((key, value) in stored) {
            if (key !in out) {
                out[key] = value.isNotBlank()
            }
        }
        return out
    }

    private fun extractLxEnhancerActions(inited: JsonObject?, hasRequestHandler: Boolean): Set<String> {
        val actions = LinkedHashSet<String>()
        val sourcesObj = inited?.get("sources") as? JsonObject
        var declaredExplicitActions = false
        if (sourcesObj != null) {
            for ((_, value) in sourcesObj) {
                val srcObj = value as? JsonObject ?: continue
                val rawActions = srcObj["actions"] as? JsonArray ?: continue
                declaredExplicitActions = true
                for (elem in rawActions) {
                    when (elem.jsonPrimitive.contentOrNull?.trim()?.lowercase(Locale.ROOT)) {
                        "musicurl" -> actions.add(LX_ACTION_MUSIC_URL)
                        "lyric" -> actions.add(LX_ACTION_LYRIC)
                    }
                }
            }
        }
        if (!declaredExplicitActions && hasRequestHandler) {
            actions.add(LX_ACTION_MUSIC_URL)
        }
        return actions
    }

    private fun applySourceKeyOverride(song: Song, sourceKeyOverride: String?): Song {
        val cleanOverride = sourceKeyOverride?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
            ?: return song
        val existingObj = song.sourcePayloadJson
            ?.takeIf { it.isNotBlank() }
            ?.let { raw -> runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() }
        val merged = buildJsonObject {
            existingObj?.forEach { (k, v) -> put(k, v) }
            put("lxSource", JsonPrimitive(cleanOverride))
        }
        return song.copy(sourcePayloadJson = json.encodeToString(JsonObject.serializer(), merged))
    }

    private fun mapActionFailure(err: Throwable): PluginLxActionProbeResult = when (err) {
        is PluginSourceException -> PluginLxActionProbeResult(
            ok = false,
            errorCode = err.code.name,
            errorMessage = err.message ?: err.code.name,
            httpStatus = err.httpStatus,
        )
        is PluginScriptException -> PluginLxActionProbeResult(
            ok = false,
            errorCode = err.errorCode ?: "SCRIPT_ERROR",
            errorMessage = err.message ?: "LX script error",
        )
        else -> PluginLxActionProbeResult(
            ok = false,
            errorCode = "SCRIPT_ERROR",
            errorMessage = err.message ?: err.javaClass.simpleName,
        )
    }

    private fun encodeLxMetaJson(
        name: String,
        description: String,
        version: String,
        author: String,
        homepage: String,
    ): String = json.encodeToString(
        JsonObject.serializer(),
        buildJsonObject {
            put("name", JsonPrimitive(name))
            put("description", JsonPrimitive(description))
            put("version", JsonPrimitive(version))
            put("author", JsonPrimitive(author))
            put("homepage", JsonPrimitive(homepage))
        },
    )

    companion object {
        const val HOOK_QR_CREATE: String = "qrAuth.createQr"
        const val HOOK_QR_POLL: String = "qrAuth.pollQr"
        const val LX_ACTION_MUSIC_URL: String = "lx.musicUrl"
        const val LX_ACTION_LYRIC: String = "lx.lyric"
    }
}
