package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.pluginruntime.pkg.PluginBundleDigest
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginEvalMode
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalRequest
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginScriptException
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogLimits
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSourceException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Executes MusicFree JavaScript methods via [PluginJsEngine], automatically tagging requests with
 * content-addressed [PluginJsEvalRequest.codeSha256] digests, persisting `env.storage` mutations,
 * and mapping structured [PluginErrorCode] failures.
 */
internal class PluginMethodInvoker(
    private val jsEngine: PluginJsEngine,
    private val limits: PluginWatchdogLimits,
    private val encryptedStorage: PluginEncryptedStorage?,
    private val languageProvider: () -> String,
    val json: Json,
) {
    fun currentLanguage(): String = languageProvider()

    suspend fun callMethod(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        methodPath: String,
        args: JsonArray,
        codeBundle: PluginCodeBundle? = null,
    ): JsonElement {
        val varsJson = if (userVariables.isEmpty()) "{}" else json.encodeToString(userVariables)
        val storageJson = encryptedStorage?.getSnapshotJson(pluginId) ?: "{}"
        val effectiveScriptCode = codeBundle?.entryCode ?: scriptCode
        val codeSha256 = codeBundle?.effectiveCodeSha256
            ?: PluginBundleDigest.compute(
                scriptCode = effectiveScriptCode,
                entryModulePath = null,
                packageModules = emptyMap(),
            )
        val eval = jsEngine.evaluate(
            PluginJsEvalRequest(
                pluginId = pluginId,
                mode = PluginEvalMode.CALL_MUSICFREE_METHOD,
                scriptCode = effectiveScriptCode,
                methodPath = methodPath,
                argsJson = json.encodeToString(JsonArray.serializer(), args),
                userVariablesJson = varsJson,
                storageJson = storageJson,
                language = languageProvider(),
                entryModulePath = codeBundle?.entryModulePath,
                packageModules = codeBundle?.packageModules.orEmpty(),
                packageLocalesJson = codeBundle?.packageLocalesJson,
                limits = limits,
                codeSha256 = codeSha256,
            ),
        )
        if (!eval.storagePatchJson.isNullOrBlank()) {
            try {
                encryptedStorage?.applyPatchJson(pluginId, eval.storagePatchJson)
            } catch (quotaErr: IllegalArgumentException) {
                if (eval.ok) {
                    throw PluginScriptException(
                        message = quotaErr.message ?: "Plugin storage quota exceeded",
                        errorCode = "STORAGE_QUOTA_EXCEEDED",
                        cause = quotaErr,
                        consoleLogs = eval.consoleLogs,
                    )
                }
            }
        }
        if (!eval.ok) {
            val msg = eval.errorMessage ?: "Plugin method '$methodPath' failed"
            val structuredCode = PluginErrorCode.fromWireKey(eval.errorCode)
            if (structuredCode != null) {
                throw PluginSourceException(code = structuredCode, message = msg)
            }
            throw PluginScriptException(
                message = msg,
                errorCode = eval.errorCode,
                consoleLogs = eval.consoleLogs,
            )
        }
        val rawText = eval.resultJson?.takeIf { it.isNotBlank() } ?: return JsonNull
        return runCatching { json.parseToJsonElement(rawText) }.getOrDefault(JsonNull)
    }

    fun extractArrayAndIsEnd(raw: JsonElement): Pair<JsonArray, Boolean> = when (raw) {
        is JsonArray -> raw to true
        is JsonObject -> {
            val arr = (raw["data"] as? JsonArray)
                ?: (raw["episodes"] as? JsonArray)
                ?: (raw["podcasts"] as? JsonArray)
                ?: (raw["musicList"] as? JsonArray)
                ?: (raw["items"] as? JsonArray)
                ?: (raw["list"] as? JsonArray)
                ?: JsonArray(emptyList())
            val isEnd = raw.bool("isEnd") ?: true
            arr to isEnd
        }
        else -> JsonArray(emptyList()) to true
    }

    fun parseMutationBooleanResult(
        raw: JsonElement,
        defaultValue: Boolean,
        methodName: String,
        valueKey: String,
    ): Boolean = when (raw) {
        is JsonPrimitive -> raw.booleanOrNull ?: defaultValue
        is JsonObject -> {
            if (raw.bool("ok") == false) {
                throw PluginScriptException(raw.str("message") ?: "$methodName failed")
            }
            raw.bool(valueKey)
                ?: if (valueKey == "saved") {
                    raw.bool("subscribed") ?: raw.bool("subed") ?: raw.bool("followed")
                } else {
                    null
                }
                ?: defaultValue
        }
        else -> defaultValue
    }

    fun assertMutationSucceeded(raw: JsonElement, methodName: String) {
        when (raw) {
            is JsonPrimitive -> {
                if (raw.booleanOrNull == false) {
                    throw PluginScriptException("$methodName returned false")
                }
            }
            is JsonObject -> {
                if (raw.bool("ok") == false) {
                    throw PluginScriptException(raw.str("message") ?: "$methodName failed")
                }
            }
            else -> Unit
        }
    }
}
