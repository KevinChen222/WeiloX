package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorResponse
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.registry.AutomationToolResult
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestHookCatalog
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSanitizer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSuiteId
import java.util.Locale
import kotlinx.serialization.encodeToString

/**
 * Read-only inspection, capability, catalog, schema, entity-meta, and redacted log handlers used by
 * [PluginTestToolDispatcher].
 */
internal class PluginTestToolReadHandlers(
    private val preAuthController: AdbPreAuthSessionController?,
    private val caseRegistry: PluginTestCaseRegistry,
    private val runtimeSpi: PluginTestRuntimeSpi?,
    private val fallbackLogger: PluginDiagnosticLogger?,
    private val entityRefCache: PluginTestEntityRefCache,
) {
    suspend fun handlePluginList(requestId: String): AutomationToolResult {
        val spi = runtimeSpi ?: return errorResult(requestId, AutomationErrorCodes.NOT_IMPLEMENTED, "PluginTestRuntimeSpi is not registered")
        val allPlugins = runSuspendCatching { spi.listInstalledPlugins() }.getOrElse { err ->
            return errorResult(requestId, AutomationErrorCodes.EXECUTION_FAILED, err.message ?: "Failed to list installed plugins")
        }
        val ceiling = preAuthController?.activePreAuthPluginTestCeiling()
        val visible = if (ceiling != null) allPlugins.filter { it.pluginId in ceiling } else allPlugins
        return okResult(
            AutomationJson.encodeToString(
                PluginListToolResponse(
                    requestId = requestId,
                    preAuthCeilingActive = ceiling != null,
                    totalCount = visible.size,
                    plugins = visible,
                ),
            ),
        )
    }

    suspend fun handlePluginInspect(requestId: String, args: Map<String, String>): AutomationToolResult {
        val pluginId = requiredArg(args, PluginTestToolDispatcher.ARG_PLUGIN_ID)
            ?: return errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Missing required parameter 'pluginId'")
        checkPluginCeiling(requestId, pluginId)?.let { return it }
        val spi = runtimeSpi ?: return errorResult(requestId, AutomationErrorCodes.NOT_IMPLEMENTED, "PluginTestRuntimeSpi is not registered")
        val snapshot = runSuspendCatching { spi.inspectPlugin(pluginId) }.getOrElse { err ->
            return errorResult(requestId, AutomationErrorCodes.EXECUTION_FAILED, err.message ?: "Failed to inspect plugin '$pluginId'")
        } ?: return errorResult(requestId, AutomationErrorCodes.NOT_FOUND, "Plugin '$pluginId' not found")

        val sanitized = snapshot.copy(
            name = PluginTestSanitizer.sanitizeText(snapshot.name),
            warnings = PluginTestSanitizer.sanitizeStringList(snapshot.warnings),
            manifestErrors = PluginTestSanitizer.sanitizeStringList(snapshot.manifestErrors),
        )
        return okResult(AutomationJson.encodeToString(PluginInspectToolResponse(requestId = requestId, plugin = sanitized)))
    }

    suspend fun handlePluginCapabilities(
        requestId: String,
        args: Map<String, String>,
        grantedScopes: Set<AdbAutomationScope>,
    ): AutomationToolResult {
        val pluginId = requiredArg(args, PluginTestToolDispatcher.ARG_PLUGIN_ID)
            ?: return errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Missing required parameter 'pluginId'")
        checkPluginCeiling(requestId, pluginId)?.let { return it }
        val spi = runtimeSpi ?: return errorResult(requestId, AutomationErrorCodes.NOT_IMPLEMENTED, "PluginTestRuntimeSpi is not registered")
        val snapshot = runSuspendCatching { spi.inspectPlugin(pluginId) }.getOrElse { err ->
            return errorResult(requestId, AutomationErrorCodes.EXECUTION_FAILED, err.message ?: "Failed to inspect plugin '$pluginId'")
        } ?: return errorResult(requestId, AutomationErrorCodes.NOT_FOUND, "Plugin '$pluginId' not found")

        val hasSeedData = args[PluginTestToolDispatcher.ARG_HAS_SEED_DATA].equals("true", ignoreCase = true)
        val capabilities = PluginTestHookCatalog.classifyCapabilities(
            pluginKind = snapshot.kind,
            exportedHooks = snapshot.exportedHooks,
            lxEnhancerActions = snapshot.lxEnhancerActions,
            grantedScopeWireNames = grantedScopes.map { it.wireName }.toSet(),
            authLoggedIn = snapshot.authLoggedIn,
            hasSeedData = hasSeedData,
        )
        val exportedCount = if (snapshot.kind == PluginKind.PRIMARY) snapshot.exportedHooks.size else snapshot.lxEnhancerActions.size
        return okResult(
            AutomationJson.encodeToString(
                PluginCapabilitiesToolResponse(
                    requestId = requestId,
                    pluginId = snapshot.pluginId,
                    pluginKind = snapshot.kind,
                    exportedHookCount = exportedCount,
                    capabilities = capabilities,
                ),
            ),
        )
    }

    fun handleTestCatalog(requestId: String, args: Map<String, String>): AutomationToolResult {
        val suite = args[PluginTestToolDispatcher.ARG_SUITE]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            PluginTestSuiteId.fromWireName(raw)
                ?: return errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Unknown test suite '$raw'")
        }
        val layer = args[PluginTestToolDispatcher.ARG_LAYER]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            PluginTestLayer.fromWireName(raw)
                ?: return errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Unknown test layer '$raw'")
        }
        val kind = args[PluginTestToolDispatcher.ARG_PLUGIN_KIND]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            PluginKind.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
                ?: return errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Unknown pluginKind '$raw'")
        }
        val snapshot = caseRegistry.toCatalogSnapshot(suiteId = suite, layer = layer, pluginKind = kind)
        return okResult(AutomationJson.encodeToString(PluginTestCatalogToolResponse(requestId = requestId, catalog = snapshot)))
    }

    fun handleTestSchema(requestId: String): AutomationToolResult =
        okResult(AutomationJson.encodeToString(PluginTestSchemaBuilder.buildSchemaResponse(requestId)))

    fun handleTestEntityMeta(requestId: String, args: Map<String, String>): AutomationToolResult {
        val entityRef = requiredArg(args, PluginTestToolDispatcher.ARG_ENTITY_REF)
            ?: return errorResult(requestId, AutomationErrorCodes.BAD_REQUEST, "Missing required parameter 'entityRef'")
        return when (val lookup = entityRefCache.inspectByRefId(entityRef)) {
            is EntityRefLookupResult.Found -> {
                val entity = lookup.entity
                checkPluginCeiling(requestId, entity.pluginId)?.let { return it }
                val response = PluginTestEntityMetaToolResponse(
                    requestId = requestId,
                    ref = entity.refId,
                    type = entity.kind.wireName,
                    entityId = PluginTestSanitizer.redactUrlsAndSecrets(entity.entityId),
                    pluginId = entity.pluginId,
                    serverId = entity.serverId,
                    title = PluginTestSanitizer.redactOptionalUrlsAndSecrets(entity.title.takeIf { it.isNotBlank() }),
                    subtitle = PluginTestSanitizer.redactOptionalUrlsAndSecrets(entity.subtitle),
                    hasSourcePayload = entity.sourcePayloadJson != null,
                    runId = entity.runId,
                    remainingTtlMs = entityRefCache.remainingTtlMs(entity),
                )
                okResult(AutomationJson.encodeToString(response))
            }
            is EntityRefLookupResult.Expired -> errorResult(
                requestId,
                AutomationErrorCodes.NOT_FOUND,
                "Entity ref '$entityRef' expired in host cache",
            )
            is EntityRefLookupResult.Unknown,
            is EntityRefLookupResult.ScopeMismatch,
            -> errorResult(
                requestId,
                AutomationErrorCodes.NOT_FOUND,
                "Entity ref '$entityRef' was not found in host cache",
            )
        }
    }

    suspend fun handlePluginLogs(requestId: String, args: Map<String, String>): AutomationToolResult {
        val pluginId = args[PluginTestToolDispatcher.ARG_PLUGIN_ID]?.trim()?.takeIf { it.isNotEmpty() }
        val ceiling = preAuthController?.activePreAuthPluginTestCeiling()
        if (pluginId != null) {
            checkPluginCeiling(requestId, pluginId)?.let { return it }
        }
        val startMs = args[PluginTestToolDispatcher.ARG_START_MS]?.toLongOrNull()
        val endMs = args[PluginTestToolDispatcher.ARG_END_MS]?.toLongOrNull()
        val limit = (args[PluginTestToolDispatcher.ARG_LIMIT]?.toIntOrNull() ?: PluginTestRuntimeSpi.DEFAULT_LOG_LIMIT)
            .coerceIn(1, PluginTestRuntimeSpi.MAX_LOG_LIMIT)

        val order = args[PluginTestToolDispatcher.ARG_ORDER]?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
            ?: ORDER_DESC
        if (order != ORDER_DESC && order != ORDER_ASC) {
            return errorResult(
                requestId,
                AutomationErrorCodes.BAD_REQUEST,
                "Unsupported order '$order'; expected '$ORDER_DESC' or '$ORDER_ASC'",
            )
        }
        val rawTail = args[PluginTestToolDispatcher.ARG_TAIL]?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val tail = when (rawTail) {
            null, "true" -> true
            "false" -> false
            else -> return errorResult(
                requestId,
                AutomationErrorCodes.BAD_REQUEST,
                "Unsupported tail '$rawTail'; expected 'true' or 'false'",
            )
        }
        val minLevel = args[PluginTestToolDispatcher.ARG_MIN_LEVEL]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            PluginLogLevel.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
                ?: return errorResult(
                    requestId,
                    AutomationErrorCodes.BAD_REQUEST,
                    "Unknown minLevel '$raw'; expected one of ${PluginLogLevel.entries.joinToString(",") { it.name }}",
                )
        }
        val categories = args[PluginTestToolDispatcher.ARG_CATEGORIES]?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            val tokens = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val parsed = LinkedHashSet<PluginLogCategory>(tokens.size)
            for (token in tokens) {
                val category = PluginLogCategory.entries.firstOrNull { it.name.equals(token, ignoreCase = true) }
                    ?: return errorResult(
                        requestId,
                        AutomationErrorCodes.BAD_REQUEST,
                        "Unknown log category '$token'",
                    )
                parsed += category
            }
            parsed.takeIf { it.isNotEmpty() }
        }
        val eventFilter = args[PluginTestToolDispatcher.ARG_EVENT]?.trim()?.takeIf { it.isNotEmpty() }
        val requestIdFilter = args[PluginTestToolDispatcher.ARG_FILTER_REQUEST_ID]?.trim()?.takeIf { it.isNotEmpty() }
            ?: args[PluginTestToolDispatcher.ARG_TARGET_REQUEST_ID]?.trim()?.takeIf { it.isNotEmpty() }
            ?: args[PluginTestToolDispatcher.ARG_LOG_REQUEST_ID]?.trim()?.takeIf { it.isNotEmpty() }
        val rawSinceSeq = args[PluginTestToolDispatcher.ARG_SINCE_SEQ]?.trim()?.takeIf { it.isNotEmpty() }
        val sinceSeq = if (rawSinceSeq != null) {
            rawSinceSeq.toLongOrNull() ?: return errorResult(
                requestId,
                AutomationErrorCodes.BAD_REQUEST,
                "Invalid sinceSeq '$rawSinceSeq'; expected integer",
            )
        } else {
            null
        }

        val rawEntries: List<PluginDiagnosticLogEntry> = when {
            runtimeSpi != null -> runSuspendCatching {
                runtimeSpi.queryRedactedLogsSnapshot(
                    pluginId = pluginId,
                    startEpochMs = startMs,
                    endEpochMs = endMs,
                )
            }.getOrElse { err ->
                return errorResult(requestId, AutomationErrorCodes.EXECUTION_FAILED, err.message ?: "Failed to query plugin logs")
            }
            fallbackLogger != null -> fallbackLogger.snapshot(
                pluginId = pluginId,
                limit = PluginDiagnosticLogger.DEFAULT_EXPORT_SNAPSHOT_LIMIT,
            )
                .filter { entry ->
                    (startMs == null || entry.timestampEpochMs >= startMs) &&
                        (endMs == null || entry.timestampEpochMs <= endMs)
                }
            else -> return errorResult(requestId, AutomationErrorCodes.NOT_IMPLEMENTED, "No plugin log provider is registered")
        }

        val filtered = rawEntries.filter { entry ->
            (ceiling == null || (entry.pluginId != null && entry.pluginId in ceiling)) &&
                (startMs == null || entry.timestampEpochMs >= startMs) &&
                (endMs == null || entry.timestampEpochMs <= endMs) &&
                (minLevel == null || entry.level.ordinal >= minLevel.ordinal) &&
                (categories == null || entry.category in categories) &&
                (eventFilter == null || entry.event.contains(eventFilter, ignoreCase = true)) &&
                (requestIdFilter == null || entry.requestId == requestIdFilter) &&
                (sinceSeq == null || (entry.seq != null && entry.seq!! > sinceSeq))
        }

        val chronological = if (filtered.all { it.seq != null }) {
            filtered.sortedBy { it.seq }
        } else {
            filtered.sortedBy { it.timestampEpochMs }
        }
        val truncated = chronological.size > limit
        val window = when {
            !truncated -> chronological
            tail -> chronological.takeLast(limit)
            else -> chronological.take(limit)
        }
        val ordered = if (order == ORDER_DESC) window.asReversed() else window
        val nextSeq = window.mapNotNull { it.seq }.maxOrNull() ?: sinceSeq
        val redacted = ordered.map { entry ->
            entry.copy(
                message = PluginTestSanitizer.sanitizeText(entry.message),
                detail = PluginTestSanitizer.sanitizeOptionalText(entry.detail),
            )
        }
        return okResult(
            AutomationJson.encodeToString(
                PluginLogsToolResponse(
                    requestId = requestId,
                    pluginId = pluginId,
                    order = order,
                    totalCount = redacted.size,
                    nextSeq = nextSeq,
                    truncated = truncated,
                    entries = redacted,
                ),
            ),
        )
    }

    private companion object {
        const val ORDER_DESC: String = "desc"
        const val ORDER_ASC: String = "asc"
    }

    fun checkPluginCeiling(requestId: String, pluginId: String): AutomationToolResult? {
        if (preAuthController != null && !preAuthController.isPluginTestReadAuthorized(pluginId)) {
            return errorResult(
                requestId,
                AutomationErrorCodes.SCOPE_DENIED,
                "Plugin '$pluginId' is not authorized under current pre-authorization plugin test bounds",
            )
        }
        return null
    }

    fun requiredArg(args: Map<String, String>, key: String): String? =
        args[key]?.trim()?.takeIf { it.isNotEmpty() }

    fun okResult(payloadJson: String): AutomationToolResult = AutomationToolResult(ok = true, payloadJson = payloadJson)

    fun errorResult(requestId: String, errorCode: String, message: String): AutomationToolResult =
        AutomationToolResult(
            ok = false,
            payloadJson = AutomationJson.encodeToString(
                AutomationErrorResponse(errorCode = errorCode, message = message, requestId = requestId),
            ),
            errorCode = errorCode,
            message = message,
        )
}
