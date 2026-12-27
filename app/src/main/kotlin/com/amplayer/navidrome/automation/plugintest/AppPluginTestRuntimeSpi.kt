package com.amplayer.navidrome.automation.plugintest

import com.amplayer.navidrome.automation.agent.resolvePluginAccountRef
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.buildLowPriorityTrafficContext
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.mapFailureOutcome
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.missingSeedOutcome
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.parseQualityTier
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.parseServerId
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.reconstructSong
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.sanitizeResolvedStreamOutcome
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSupport.toLyricProbe
import com.amplayer.navidrome.core.automation.plugintest.PluginTestHookExecutionOutcome
import com.amplayer.navidrome.core.automation.plugintest.PluginTestHookExecutionRequest
import com.amplayer.navidrome.core.automation.plugintest.PluginTestInspectionSnapshot
import com.amplayer.navidrome.core.automation.plugintest.PluginTestPluginSummary
import com.amplayer.navidrome.core.automation.plugintest.PluginTestRuntimeSpi
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.pluginruntime.testing.PluginRuntimeExportSnapshot
import com.amplayer.navidrome.core.pluginruntime.testing.PluginRuntimeTestBridge
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.NoOpPluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDrmLicenseResolver
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginLyricsResolver
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginTrafficBudgetTracker
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.source.StreamUrlResolver
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestContractCheck
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestHookCatalog
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSanitizer
import java.util.Locale
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.withContext

/**
 * Host `:app` implementation of [PluginTestRuntimeSpi] delegating directly to existing plugin
 * coordinators and [PluginRuntimeTestBridge].
 *
 * Covers all 49 primary plugin hooks and both LX Music v2.0+ enhancer actions under
 * [com.amplayer.navidrome.core.source.PluginTrafficPriority.LOW] priority with strict redaction
 * and opaque host-only entity payload handling.
 */
@Singleton
class AppPluginTestRuntimeSpi internal constructor(
    private val pluginManager: PluginManager?,
    private val sourceRegistry: SourceRegistry?,
    private val streamUrlResolver: StreamUrlResolver?,
    private val lyricsResolver: PluginLyricsResolver?,
    private val drmLicenseResolver: PluginDrmLicenseResolver?,
    private val rateLimitInspector: PluginRateLimitInspector,
    private val diagnosticLogger: PluginDiagnosticLogger,
    private val runtimeBridge: PluginRuntimeTestBridge?,
    private val clock: MonotonicClock,
    private val preAuthController: AdbPreAuthSessionController? = null,
) : PluginTestRuntimeSpi {

    @Inject
    constructor(
        optionalPluginManager: Optional<PluginManager>,
        optionalSourceRegistry: Optional<SourceRegistry>,
        optionalStreamUrlResolver: Optional<StreamUrlResolver>,
        optionalLyricsResolver: Optional<PluginLyricsResolver>,
        optionalDrmLicenseResolver: Optional<PluginDrmLicenseResolver>,
        optionalRateLimitInspector: Optional<PluginRateLimitInspector>,
        optionalDiagnosticLogger: Optional<PluginDiagnosticLogger>,
        optionalRuntimeBridge: Optional<PluginRuntimeTestBridge>,
        clock: MonotonicClock,
        preAuthController: AdbPreAuthSessionController,
    ) : this(
        pluginManager = optionalPluginManager.orElse(null),
        sourceRegistry = optionalSourceRegistry.orElse(null),
        streamUrlResolver = optionalStreamUrlResolver.orElse(null),
        lyricsResolver = optionalLyricsResolver.orElse(null),
        drmLicenseResolver = optionalDrmLicenseResolver.orElse(null),
        rateLimitInspector = optionalRateLimitInspector.orElse(NoOpPluginRateLimitInspector),
        diagnosticLogger = optionalDiagnosticLogger.orElse(NoOpPluginDiagnosticLogger),
        runtimeBridge = optionalRuntimeBridge.orElse(null),
        clock = clock,
        preAuthController = preAuthController,
    )

    override suspend fun listInstalledPlugins(): List<PluginTestPluginSummary> =
        pluginManager?.installedPlugins?.value.orEmpty().map { plugin ->
            val rateSnap = rateLimitInspector.rateLimitSnapshot(plugin.pluginId)
            PluginTestPluginSummary(
                pluginId = plugin.pluginId,
                serverId = plugin.serverId.value,
                name = PluginTestSanitizer.sanitizeText(plugin.name),
                version = plugin.version,
                kind = plugin.kind,
                enabled = plugin.enabled,
                contentSha256 = plugin.contentSha256,
                packageFormat = plugin.packageFormat,
                authLoggedIn = plugin.authState.loggedIn,
                accountRef = resolvePluginAccountRef(plugin),
                attachedEnhancerId = plugin.attachedEnhancerId,
                rateLimitCooldownMs = if (rateSnap.isCoolingDown) rateSnap.remainingCooldownMs else 0L,
                packageId = plugin.packageId,
                instanceId = plugin.instanceId,
                supportsMultiInstance = plugin.supportsMultiInstance,
            )
        }

    override suspend fun inspectPlugin(pluginId: String): PluginTestInspectionSnapshot? {
        val cleanId = pluginId.trim()
        if (cleanId.isEmpty()) return null
        val plugin = findInstalledPlugin(cleanId) ?: return null
        val exports = inspectRealExports(plugin)
        val varPresence = resolveUserVariablePresence(plugin)
        val rateSnap = rateLimitInspector.rateLimitSnapshot(plugin.pluginId)
        val searchTypes = buildSet {
            plugin.supportedSearchTypes.forEach { add(it.musicFreeKey) }
            plugin.customSearchTabs.forEach { add(it.id) }
        }
        val liveSource = sourceRegistry?.getSource(plugin.serverId)
        val caps = liveSource?.capabilities ?: plugin.capabilities
        val scrobblePolicy = (liveSource?.scrobblePolicy ?: plugin.scrobblePolicy).normalized()
        val autoUpdatePreAuthorized = preAuthController?.let { controller ->
            controller.isPluginAutoUpdatePreAuthorized(plugin.pluginId) ||
                (plugin.packageId != plugin.pluginId && controller.isPluginAutoUpdatePreAuthorized(plugin.packageId))
        } == true
        return PluginTestInspectionSnapshot(
            pluginId = plugin.pluginId,
            serverId = plugin.serverId.value,
            name = PluginTestSanitizer.sanitizeText(plugin.name),
            version = plugin.version,
            kind = plugin.kind,
            enabled = plugin.enabled,
            contentSha256 = plugin.contentSha256,
            hostVersion = exports.hostVersion,
            minHostVersion = plugin.minHostVersion,
            packageFormat = plugin.packageFormat,
            declaredDomains = plugin.declaredDomains.toList(),
            networkPolicyAllowedHosts = plugin.networkPolicy.allowedHosts.toList(),
            allowPrivateNetwork = plugin.networkPolicy.allowPrivateNetwork,
            exportedHooks = exports.exportedHooks,
            lxEnhancerActions = exports.lxEnhancerActions,
            supportedSearchTypes = searchTypes,
            authLoggedIn = plugin.authState.loggedIn,
            accountRef = resolvePluginAccountRef(plugin),
            authRevision = pluginManager?.authRevision?.value ?: 0L,
            hasWebAuth = plugin.authSpec.hasWebAuth,
            hasQrAuth = plugin.authSpec.hasQrAuth,
            userVariablePresence = varPresence,
            rateLimitCooldownMs = if (rateSnap.isCoolingDown) rateSnap.remainingCooldownMs else 0L,
            rateLimitUnknownRecovery = rateSnap.unknownRecovery,
            cacheEntryCount = exports.cacheEntryCount,
            manifestErrors = PluginTestSanitizer.sanitizeStringList(exports.manifestErrors),
            warnings = PluginTestSanitizer.sanitizeStringList(exports.warnings),
            packageId = plugin.packageId,
            instanceId = plugin.instanceId,
            supportsMultiInstance = plugin.supportsMultiInstance,
            supportsFullCatalogSync = caps.supportsFullCatalogSync,
            supportsScrobble = caps.supportsScrobble,
            scrobblePolicy = scrobblePolicy,
            autoUpdatePreAuthorized = autoUpdatePreAuthorized,
        )
    }

    override suspend fun executeHook(request: PluginTestHookExecutionRequest): PluginTestHookExecutionOutcome {
        val startMonoMs = clock.elapsedRealtimeMillis()
        val plugin = findInstalledPlugin(request.pluginId) ?: return PluginTestHookExecutionOutcome(
            ok = false,
            actual = "Plugin '${request.pluginId}' is not installed",
            failedStage = "plugin_lookup",
            rootCauseCategory = PluginTestRootCauseCategory.MANIFEST_ERROR,
        )

        if (request.layer == PluginTestLayer.CONTRACT) {
            return executeContractCheck(plugin, request.hookName, startMonoMs)
        }

        val budgetTracker = PluginTrafficBudgetTracker(maxHttpRequests = request.maxHttpRequests.coerceAtLeast(1))
        val trafficContext = buildLowPriorityTrafficContext(request, budgetTracker)

        if (isLxAction(request.hookName) || plugin.kind == PluginKind.LX_ENHANCER) {
            return withContext(trafficContext) {
                executeLxHook(plugin, request, budgetTracker, startMonoMs)
            }
        }

        val serverId = parseServerId(request.serverId.ifBlank { plugin.serverId.value })
        val source = sourceRegistry?.getSource(serverId)

        return withContext(trafficContext) {
            runSuspendCatching {
                val catalogOutcome = if (source != null && request.hookName in AppPluginTestCatalogHooks.SUPPORTED_HOOKS) {
                    AppPluginTestCatalogHooks.execute(
                        source = source,
                        serverId = serverId,
                        request = request,
                        budgetTracker = budgetTracker,
                        streamUrlResolver = streamUrlResolver,
                        lyricsResolver = lyricsResolver,
                        drmLicenseResolver = drmLicenseResolver,
                        startMonoMs = startMonoMs,
                        nowMonoMs = clock::elapsedRealtimeMillis,
                    )
                } else {
                    null
                }
                if (catalogOutcome != null) return@runSuspendCatching catalogOutcome

                val accountOutcome = if (request.hookName in AppPluginTestAccountAndMutationHooks.SUPPORTED_HOOKS) {
                    AppPluginTestAccountAndMutationHooks.execute(
                        pluginId = plugin.pluginId,
                        source = source,
                        serverId = serverId,
                        pluginManager = pluginManager,
                        request = request,
                        budgetTracker = budgetTracker,
                        startMonoMs = startMonoMs,
                        nowMonoMs = clock::elapsedRealtimeMillis,
                    )
                } else {
                    null
                }
                if (accountOutcome != null) return@runSuspendCatching accountOutcome

                PluginTestHookExecutionOutcome(
                    ok = false,
                    actual = if (source == null) {
                        "Active MusicSource not registered for '${serverId.value}'"
                    } else {
                        "Unsupported hook '${request.hookName}'"
                    },
                    durationMs = (clock.elapsedRealtimeMillis() - startMonoMs).coerceAtLeast(0L),
                    failedStage = "hook_dispatch",
                    rootCauseCategory = PluginTestRootCauseCategory.HOOK_IMPLEMENTATION_ERROR,
                )
            }.getOrElse { err ->
                mapFailureOutcome(
                    pluginId = plugin.pluginId,
                    hookName = request.hookName,
                    err = err,
                    budgetTracker = budgetTracker,
                    rateLimitInspector = rateLimitInspector,
                    durationMs = (clock.elapsedRealtimeMillis() - startMonoMs).coerceAtLeast(0L),
                )
            }
        }
    }

    override suspend fun queryRedactedLogs(
        pluginId: String?,
        startEpochMs: Long?,
        endEpochMs: Long?,
        limit: Int,
    ): List<PluginDiagnosticLogEntry> {
        val boundedLimit = limit.coerceIn(1, PluginTestRuntimeSpi.MAX_LOG_LIMIT)
        return queryRedactedLogsSnapshot(
            pluginId = pluginId,
            startEpochMs = startEpochMs,
            endEpochMs = endEpochMs,
        ).takeLast(boundedLimit)
    }

    override suspend fun queryRedactedLogsSnapshot(
        pluginId: String?,
        startEpochMs: Long?,
        endEpochMs: Long?,
    ): List<PluginDiagnosticLogEntry> {
        val raw = diagnosticLogger.snapshot(
            pluginId = pluginId?.trim()?.takeIf { it.isNotEmpty() },
            limit = PluginDiagnosticLogger.DEFAULT_EXPORT_SNAPSHOT_LIMIT,
        )
        return raw.asSequence()
            .filter { entry ->
                (startEpochMs == null || entry.timestampEpochMs >= startEpochMs) &&
                    (endEpochMs == null || entry.timestampEpochMs <= endEpochMs)
            }
            .map { entry ->
                entry.copy(
                    message = PluginTestSanitizer.sanitizeText(entry.message),
                    detail = PluginTestSanitizer.sanitizeOptionalText(entry.detail),
                )
            }
            .toList()
    }

    private suspend fun executeContractCheck(
        plugin: InstalledPlugin,
        hookName: String,
        startMonoMs: Long,
    ): PluginTestHookExecutionOutcome {
        val exports = inspectRealExports(plugin)
        val descriptor = PluginTestHookCatalog.findHook(hookName)
        val exported = when (plugin.kind) {
            PluginKind.PRIMARY -> hookName in exports.exportedHooks ||
                descriptor?.aliases?.any { it in exports.exportedHooks } == true
            PluginKind.LX_ENHANCER -> hookName in exports.lxEnhancerActions ||
                descriptor?.aliases?.any { it in exports.lxEnhancerActions } == true
        }
        val checks = listOf(
            PluginTestContractCheck("hook_exported", exported, "exported", if (exported) "exported" else "absent"),
            PluginTestContractCheck(
                "manifest_clean",
                exports.manifestErrors.isEmpty(),
                "0 manifest errors",
                "${exports.manifestErrors.size} error(s)",
            ),
        )
        val ok = exported && exports.manifestErrors.isEmpty()
        return PluginTestHookExecutionOutcome(
            ok = ok,
            expected = "hook '$hookName' exported with clean manifest",
            actual = if (ok) "contract verified via real sandbox export inspection" else "contract check failed",
            durationMs = (clock.elapsedRealtimeMillis() - startMonoMs).coerceAtLeast(0L),
            contractChecks = checks,
            failedStage = if (ok) null else "contract_export",
            rootCauseCategory = when {
                ok -> null
                exports.manifestErrors.isNotEmpty() -> PluginTestRootCauseCategory.MANIFEST_ERROR
                else -> PluginTestRootCauseCategory.CONTRACT_MISMATCH
            },
        )
    }

    private suspend fun executeLxHook(
        enhancer: InstalledPlugin,
        request: PluginTestHookExecutionRequest,
        budgetTracker: PluginTrafficBudgetTracker,
        startMonoMs: Long,
    ): PluginTestHookExecutionOutcome {
        val elapsed: () -> Long = { (clock.elapsedRealtimeMillis() - startMonoMs).coerceAtLeast(0L) }
        val bridge = runtimeBridge ?: return PluginTestHookExecutionOutcome(
            ok = false,
            actual = "PluginRuntimeTestBridge is not bound for LX enhancer execution",
            durationMs = elapsed(),
            failedStage = "lx_bridge_missing",
            rootCauseCategory = PluginTestRootCauseCategory.UNVERIFIED_ROOT_CAUSE,
        )
        val serverId = parseServerId(request.serverId.ifBlank { enhancer.serverId.value })
        val song = reconstructSong(serverId, request.resolvedEntity, request.params)
            ?: return missingSeedOutcome(request.hookName, "songId")
        val tier = parseQualityTier(request.params["quality"])
        val sourceKeyOverride = request.params["lxSource"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: request.params["source"]?.trim()?.takeIf { it.isNotEmpty() }

        val probe = runSuspendCatching {
            bridge.executeLxAction(enhancer, request.hookName, song, tier, sourceKeyOverride)
        }.getOrElse { err ->
            return mapFailureOutcome(enhancer.pluginId, request.hookName, err, budgetTracker, rateLimitInspector, elapsed())
        }

        if (!probe.ok) {
            return PluginTestHookExecutionOutcome(
                ok = false,
                actual = PluginTestSanitizer.sanitizeText(probe.errorMessage ?: probe.errorCode ?: "LX action failed"),
                durationMs = elapsed(),
                httpRequestCount = budgetTracker.httpRequestsUsed(),
                httpStatus = probe.httpStatus,
                businessErrorCode = probe.errorCode,
                failedStage = "lx:${request.hookName}",
                rootCauseCategory = PluginTestHookCatalog.classifyRootCause(
                    businessErrorCode = probe.errorCode,
                    httpStatus = probe.httpStatus,
                    failedStage = "lx:${request.hookName}",
                ),
            )
        }
        val normalizedAction = request.hookName.trim().lowercase(Locale.ROOT).removePrefix("lx.")
        return when (normalizedAction) {
            "musicurl" -> sanitizeResolvedStreamOutcome(probe.resolvedStream, budgetTracker, elapsed(), request.bypassCache)
            "lyric" -> PluginTestHookExecutionOutcome(
                ok = true,
                actual = "lx.lyric resolved (lines=${probe.rawLyrics?.lines?.size ?: 0}, hasLrc=${!probe.rawLyrics?.rawLrc.isNullOrBlank()})",
                durationMs = elapsed(),
                httpRequestCount = budgetTracker.httpRequestsUsed(),
                entityCount = if (probe.rawLyrics != null && !probe.rawLyrics!!.isEmpty) 1 else 0,
                lyricProbe = probe.rawLyrics?.let(::toLyricProbe),
            )
            else -> PluginTestHookExecutionOutcome(
                ok = false,
                actual = "Unsupported LX action '${request.hookName}'",
                durationMs = elapsed(),
                failedStage = "lx_dispatch",
                rootCauseCategory = PluginTestRootCauseCategory.CONTRACT_MISMATCH,
            )
        }
    }

    private suspend fun inspectRealExports(plugin: InstalledPlugin): PluginRuntimeExportSnapshot =
        runtimeBridge?.let { bridge ->
            runSuspendCatching { bridge.inspectInstalledExports(plugin) }.getOrElse { err ->
                PluginRuntimeExportSnapshot(
                    hostVersion = "unknown",
                    manifestErrors = listOf("Export inspection failed: ${err.message ?: err.javaClass.simpleName}"),
                )
            }
        } ?: PluginRuntimeExportSnapshot(
            hostVersion = "unknown",
            manifestErrors = listOf("PluginRuntimeTestBridge is not bound; cannot inspect real exported hooks"),
        )

    private suspend fun resolveUserVariablePresence(plugin: InstalledPlugin): Map<String, Boolean> {
        runtimeBridge?.let { bridge ->
            runSuspendCatching { bridge.userVariablePresence(plugin) }.getOrNull()?.let { return it }
        }
        val stored = pluginManager?.let { mgr ->
            runSuspendCatching { mgr.getUserVariables(plugin.pluginId) }.getOrNull()
        }.orEmpty()
        return buildMap {
            plugin.authSpec.userVariables.forEach { spec -> put(spec.key, !stored[spec.key].isNullOrBlank()) }
            stored.forEach { (k, v) -> if (k !in this) put(k, v.isNotBlank()) }
        }
    }

    private fun findInstalledPlugin(pluginId: String): InstalledPlugin? {
        val raw = pluginId.trim()
        val scopeKey = raw.removePrefix("plugin:")
        return pluginManager?.installedPlugins?.value?.firstOrNull { plugin ->
            plugin.pluginId == scopeKey || plugin.serverId.value == raw
        }
    }

    private fun isLxAction(hookName: String): Boolean {
        val cleaned = hookName.trim().lowercase(Locale.ROOT)
        return cleaned == "lx.musicurl" || cleaned == "lx.lyric" || cleaned == "musicurl" || cleaned == "lyric"
    }
}
