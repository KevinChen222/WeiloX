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
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestHookCatalog
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSanitizer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSuiteId
import kotlinx.serialization.encodeToString

/**
 * Read-only inspection, capability, catalog, schema, and redacted log handlers used by
 * [PluginTestToolDispatcher].
 */
internal class PluginTestToolReadHandlers(
    private val preAuthController: AdbPreAuthSessionController?,
    private val caseRegistry: PluginTestCaseRegistry,
    private val runtimeSpi: PluginTestRuntimeSpi?,
    private val fallbackLogger: PluginDiagnosticLogger?,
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

        val rawEntries: List<PluginDiagnosticLogEntry> = when {
            runtimeSpi != null -> runSuspendCatching {
                runtimeSpi.queryRedactedLogs(pluginId = pluginId, startEpochMs = startMs, endEpochMs = endMs, limit = limit)
            }.getOrElse { err ->
                return errorResult(requestId, AutomationErrorCodes.EXECUTION_FAILED, err.message ?: "Failed to query plugin logs")
            }
            fallbackLogger != null -> fallbackLogger.snapshot(pluginId = pluginId, limit = limit)
                .filter { entry ->
                    (startMs == null || entry.timestampEpochMs >= startMs) &&
                        (endMs == null || entry.timestampEpochMs <= endMs)
                }
            else -> return errorResult(requestId, AutomationErrorCodes.NOT_IMPLEMENTED, "No plugin log provider is registered")
        }

        val authorized = if (ceiling != null) {
            rawEntries.filter { entry -> entry.pluginId != null && entry.pluginId in ceiling }
        } else {
            rawEntries
        }
        val redacted = authorized.take(limit).map { entry ->
            entry.copy(
                message = PluginTestSanitizer.sanitizeText(entry.message),
                detail = PluginTestSanitizer.sanitizeOptionalText(entry.detail),
            )
        }
        return okResult(
            AutomationJson.encodeToString(
                PluginLogsToolResponse(requestId = requestId, pluginId = pluginId, totalCount = redacted.size, entries = redacted),
            ),
        )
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
