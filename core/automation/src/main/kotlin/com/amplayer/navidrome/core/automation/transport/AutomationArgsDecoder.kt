package com.amplayer.navidrome.core.automation.transport

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Decodes colon-safe Base64-encoded JSON argument bundles (`--extra argsJsonB64:s:<base64>`)
 * for Android `adb shell content call`, which rejects unencoded colons (`:`) in `--extra` values
 * (such as `serverId=plugin:<id>` or JSON payloads containing `:`).
 */
object AutomationArgsDecoder {

    const val EXTRA_ARGS_JSON_B64: String = "argsJsonB64"
    const val EXTRA_PAYLOAD_JSON_B64: String = "payloadJsonB64"
    const val EXTRA_PAYLOAD_JSON: String = "payloadJson"

    sealed interface DecodeResult {
        data class Expanded(
            val extras: Map<String, String>,
            val decodedJsonObject: JsonObject?,
        ) : DecodeResult

        data class Invalid(
            val errorCode: String,
            val message: String,
        ) : DecodeResult
    }

    /**
     * Expands `argsJsonB64` (or `payloadJsonB64`) into flat string extras while also preserving
     * the typed [JsonObject] for structured tool invocations. Explicit non-B64 extras override
     * keys decoded from `argsJsonB64`.
     */
    fun expandCallExtras(rawExtras: Map<String, String>): DecodeResult {
        val rawB64 = rawExtras[EXTRA_ARGS_JSON_B64]?.trim()?.takeIf { it.isNotEmpty() }
            ?: rawExtras[EXTRA_PAYLOAD_JSON_B64]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return DecodeResult.Expanded(extras = rawExtras, decodedJsonObject = null)

        val decodedJson = decodeBase64ToJsonObject(rawB64)
            ?: return DecodeResult.Invalid(
                errorCode = AutomationErrorCodes.BAD_REQUEST,
                message = "Invalid '$EXTRA_ARGS_JSON_B64': must be valid Base64-encoded UTF-8 JSON object",
            )

        val merged = LinkedHashMap<String, String>(rawExtras.size + decodedJson.size)
        for ((key, element) in decodedJson) {
            val cleanKey = key.trim()
            if (cleanKey.isEmpty() || element is JsonNull) continue
            merged[cleanKey] = elementToScalarString(element)
        }
        // Preserve explicit caller extras (except the B64 transport wrappers) with higher priority.
        for ((key, value) in rawExtras) {
            if (key == EXTRA_ARGS_JSON_B64 || key == EXTRA_PAYLOAD_JSON_B64) continue
            merged[key] = value
        }
        if (EXTRA_PAYLOAD_JSON !in merged) {
            merged[EXTRA_PAYLOAD_JSON] = decodedJson.toString()
        }
        return DecodeResult.Expanded(extras = merged, decodedJsonObject = decodedJson)
    }

    /**
     * Decodes either standard (`+`, `/`) or URL-safe (`-`, `_`) Base64, with or without `=`
     * padding, into a UTF-8 JSON object.
     */
    fun decodeBase64ToJsonObject(rawBase64: String): JsonObject? {
        val trimmed = rawBase64.trim()
        if (trimmed.isEmpty()) return null
        val bytes = decodeBase64Bytes(trimmed) ?: return null
        val text = bytes.toString(StandardCharsets.UTF_8).trim()
        if (!text.startsWith("{")) return null
        return try {
            AutomationJson.parseToJsonElement(text) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun decodeBase64Bytes(input: String): ByteArray? {
        val compact = input.filterNot { it.isWhitespace() }
        if (compact.isEmpty()) return null
        val useUrlSafe = '-' in compact || '_' in compact
        return try {
            if (useUrlSafe) {
                Base64.getUrlDecoder().decode(compact)
            } else {
                Base64.getDecoder().decode(compact)
            }
        } catch (_: IllegalArgumentException) {
            try {
                if (useUrlSafe) {
                    Base64.getDecoder().decode(compact)
                } else {
                    Base64.getUrlDecoder().decode(compact)
                }
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }

    private fun elementToScalarString(element: JsonElement): String = when (element) {
        is JsonPrimitive -> element.contentOrNull ?: element.content
        is JsonObject, is JsonArray -> element.toString()
    }
}
