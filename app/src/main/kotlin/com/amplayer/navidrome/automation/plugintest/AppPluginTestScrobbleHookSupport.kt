package com.amplayer.navidrome.automation.plugintest

import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.missingSeedOutcome
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.reconstructSong
import com.amplayer.navidrome.core.automation.plugintest.PluginTestHookExecutionOutcome
import com.amplayer.navidrome.core.automation.plugintest.PluginTestHookExecutionRequest
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginScrobbleItem
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.PluginTrafficBudgetTracker
import com.amplayer.navidrome.core.source.ScrobbleEndReason
import com.amplayer.navidrome.core.source.ScrobbleEventType
import com.amplayer.navidrome.core.source.ScrobbleMediaType
import com.amplayer.navidrome.core.source.ScrobbleSourceContext
import com.amplayer.navidrome.core.source.ScrobbleSourceType
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSanitizer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Parses single-item flat parameters or batch `itemsJson` arrays for `runtime.hook.scrobble`
 * while preserving host-only `sourcePayloadJson` from cached entity refs and rejecting sensitive
 * fields inside caller-supplied JSON.
 */
internal object AppPluginTestScrobbleHookSupport {

    private sealed interface ParsedItems {
        data class Ok(val items: List<PluginScrobbleItem>) : ParsedItems
        data class Invalid(val outcome: PluginTestHookExecutionOutcome) : ParsedItems
    }

    suspend fun execute(
        source: MusicSource,
        serverId: ServerId,
        request: PluginTestHookExecutionRequest,
        budgetTracker: PluginTrafficBudgetTracker,
        elapsed: () -> Long,
    ): PluginTestHookExecutionOutcome {
        val submission = !request.params["submission"].equals("false", ignoreCase = true)
        val rawItemsJson = request.params["itemsJson"]?.trim()?.takeIf { it.isNotEmpty() }
        val items = if (rawItemsJson != null) {
            when (val parsed = parseBatchItems(serverId, request, rawItemsJson)) {
                is ParsedItems.Ok -> parsed.items
                is ParsedItems.Invalid -> return parsed.outcome
            }
        } else {
            val single = buildSingleItem(serverId, request)
                ?: return missingSeedOutcome("scrobble", "songId")
            listOf(single)
        }
        val accepted = source.scrobble(
            PluginScrobbleRequest(items = items, submission = submission),
        ).getOrThrow()
        val summary = if (items.size == 1) {
            val item = items.single()
            "items=1, songId=${item.song.id}, submission=$submission, " +
                "eventType=${item.eventType?.wireKey ?: "default"}, ok=$accepted"
        } else {
            "items=${items.size}, submission=$submission, ok=$accepted"
        }
        return PluginTestHookExecutionOutcome(
            ok = true,
            actual = summary,
            durationMs = elapsed(),
            httpRequestCount = budgetTracker.httpRequestsUsed(),
            entityCount = if (accepted) items.size else 0,
        )
    }

    private fun buildSingleItem(
        serverId: ServerId,
        request: PluginTestHookExecutionRequest,
    ): PluginScrobbleItem? {
        val song = reconstructSong(serverId, request.resolvedEntity, request.params) ?: return null
        val sourceContext = request.params["sourceType"]?.let { rawType ->
            ScrobbleSourceType.fromWireKey(rawType)?.let { type ->
                ScrobbleSourceContext(
                    type = type,
                    sourceId = request.params["sourceId"]?.trim()?.takeIf { it.isNotEmpty() },
                    title = request.params["sourceTitle"]?.trim()?.takeIf { it.isNotEmpty() },
                )
            }
        }
        return PluginScrobbleItem(
            song = song,
            playedAtEpochMs = request.params["playedAtEpochMs"]?.toLongOrNull(),
            startedAtEpochMs = request.params["startedAtEpochMs"]?.toLongOrNull(),
            endedAtEpochMs = request.params["endedAtEpochMs"]?.toLongOrNull(),
            playedDurationMs = request.params["playedDurationMs"]?.toLongOrNull(),
            durationMs = request.params["durationMs"]?.toLongOrNull(),
            startPositionMs = request.params["startPositionMs"]?.toLongOrNull(),
            endPositionMs = request.params["endPositionMs"]?.toLongOrNull(),
            playbackSpeed = request.params["playbackSpeed"]?.toFloatOrNull(),
            endReason = ScrobbleEndReason.fromWireKey(request.params["endReason"]),
            eventType = ScrobbleEventType.fromWireKey(request.params["eventType"]),
            mediaType = ScrobbleMediaType.fromWireKey(request.params["mediaType"]),
            sourceContext = sourceContext,
            isOfflinePlayback = request.params["isOfflinePlayback"]?.let { it.equals("true", ignoreCase = true) },
        )
    }

    private fun parseBatchItems(
        serverId: ServerId,
        request: PluginTestHookExecutionRequest,
        rawItemsJson: String,
    ): ParsedItems {
        val parsed = try {
            AutomationJson.parseToJsonElement(rawItemsJson)
        } catch (_: SerializationException) {
            return ParsedItems.Invalid(invalidBatch("Invalid 'itemsJson'; expected JSON array of scrobble items"))
        } catch (_: IllegalArgumentException) {
            return ParsedItems.Invalid(invalidBatch("Invalid 'itemsJson'; expected JSON array of scrobble items"))
        }
        val array = parsed as? JsonArray
            ?: return ParsedItems.Invalid(invalidBatch("Invalid 'itemsJson'; expected JSON array"))
        if (array.isEmpty()) {
            return ParsedItems.Invalid(invalidBatch("'itemsJson' must contain at least 1 scrobble item"))
        }
        if (array.size > PluginScrobblePolicy.MAX_BATCH_SIZE) {
            return ParsedItems.Invalid(
                invalidBatch("'itemsJson' exceeds max batch size of ${PluginScrobblePolicy.MAX_BATCH_SIZE}"),
            )
        }
        val items = ArrayList<PluginScrobbleItem>(array.size)
        for ((index, element) in array.withIndex()) {
            val obj = element as? JsonObject
                ?: return ParsedItems.Invalid(invalidBatch("'itemsJson[$index]' must be a JSON object"))
            for (key in obj.keys) {
                if (PluginTestSanitizer.isSensitiveParamKey(key)) {
                    return ParsedItems.Invalid(
                        invalidBatch("Sensitive field '$key' is not allowed inside 'itemsJson[$index]'"),
                    )
                }
            }
            val itemRefId = obj.stringField("entityRef")
            val cachedEntity = when {
                itemRefId != null -> request.resolvedEntitiesByRef[itemRefId]
                    ?: request.resolvedEntity?.takeIf { it.refId == itemRefId }
                    ?: return ParsedItems.Invalid(invalidBatch("Unresolved entityRef '$itemRefId' in 'itemsJson[$index]'"))
                array.size == 1 && obj.stringField("songId") == null && obj.stringField("id") == null ->
                    request.resolvedEntity
                else -> null
            }
            val itemParams = buildMap {
                obj.stringField("songId")?.let { put("songId", it) }
                obj.stringField("id")?.let { put("id", it) }
                obj.stringField("title")?.let { put("title", it) }
                obj.stringField("artist")?.let { put("artist", it) }
            }
            val song = reconstructSong(serverId, cachedEntity, itemParams)
                ?: return ParsedItems.Invalid(invalidBatch("'itemsJson[$index]' requires 'entityRef' or 'songId'"))
            val sourceContext = parseSourceContext(obj)
            items += PluginScrobbleItem(
                song = song,
                playedAtEpochMs = obj.longField("playedAtEpochMs"),
                startedAtEpochMs = obj.longField("startedAtEpochMs"),
                endedAtEpochMs = obj.longField("endedAtEpochMs"),
                playedDurationMs = obj.longField("playedDurationMs"),
                durationMs = obj.longField("durationMs"),
                startPositionMs = obj.longField("startPositionMs"),
                endPositionMs = obj.longField("endPositionMs"),
                playbackSpeed = obj.floatField("playbackSpeed"),
                endReason = ScrobbleEndReason.fromWireKey(obj.stringField("endReason")),
                eventType = ScrobbleEventType.fromWireKey(obj.stringField("eventType")),
                mediaType = ScrobbleMediaType.fromWireKey(obj.stringField("mediaType")),
                sourceContext = sourceContext,
                isOfflinePlayback = obj.boolField("isOfflinePlayback"),
            )
        }
        return ParsedItems.Ok(items)
    }

    private fun parseSourceContext(obj: JsonObject): ScrobbleSourceContext? {
        val nested = obj["sourceContext"] as? JsonObject
        val rawType = nested?.stringField("type") ?: obj.stringField("sourceType") ?: return null
        val type = ScrobbleSourceType.fromWireKey(rawType) ?: return null
        val sourceId = nested?.stringField("sourceId") ?: obj.stringField("sourceId")
        val title = nested?.stringField("title") ?: obj.stringField("sourceTitle")
        return ScrobbleSourceContext(type = type, sourceId = sourceId, title = title)
    }

    private fun JsonObject.stringField(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun JsonObject.longField(key: String): Long? =
        (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.trim()?.toLongOrNull() }

    private fun JsonObject.floatField(key: String): Float? =
        (this[key] as? JsonPrimitive)?.let { it.floatOrNull ?: it.contentOrNull?.trim()?.toFloatOrNull() }

    private fun JsonObject.boolField(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.let {
            it.booleanOrNull ?: it.contentOrNull?.trim()?.let { s ->
                when {
                    s.equals("true", ignoreCase = true) -> true
                    s.equals("false", ignoreCase = true) -> false
                    else -> null
                }
            }
        }

    private fun invalidBatch(message: String): PluginTestHookExecutionOutcome = PluginTestHookExecutionOutcome(
        ok = false,
        actual = message,
        failedStage = "seed_validation",
        rootCauseCategory = PluginTestRootCauseCategory.CONTRACT_MISMATCH,
    )
}
