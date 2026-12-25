package com.amplayer.navidrome.automation.plugintest

import com.amplayer.navidrome.automation.AppAutomationStateProvider
import com.amplayer.navidrome.core.automation.capture.DiagnosticsSessionCoordinator
import com.amplayer.navidrome.core.automation.capture.DiagnosticsStartOutcome
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.plugintest.PluginIntegrationCheckOutcome
import com.amplayer.navidrome.core.automation.plugintest.PluginIntegrationCheckRequest
import com.amplayer.navidrome.core.automation.plugintest.PluginIntegrationTestSpi
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.session.SelfElevationGuard
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateProvider
import com.amplayer.navidrome.core.automation.spi.EmptyAutomationHostStateProvider
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestContractCheck
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import java.util.Locale
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Host implementation of [PluginIntegrationTestSpi] bridging [UiAutomationEngine],
 * [DiagnosticsSessionCoordinator], [AutomationHostStateProvider], and [PlaybackController]
 * for on-demand `trace`/`shots`/`video` capture correlation and UI/data consistency verification.
 */
@Singleton
class AppPluginIntegrationTestSpi internal constructor(
    private val uiAutomationEngine: UiAutomationEngine,
    private val diagnosticsCoordinator: DiagnosticsSessionCoordinator,
    private val hostStateProvider: AutomationHostStateProvider,
    private val playbackController: PlaybackController,
    private val clock: MonotonicClock,
    private val pluginManager: PluginManager? = null,
    private val sourceRegistry: SourceRegistry? = null,
) : PluginIntegrationTestSpi {

    @Inject
    constructor(
        uiAutomationEngine: UiAutomationEngine,
        diagnosticsCoordinator: DiagnosticsSessionCoordinator,
        optionalHostStateProvider: Optional<AutomationHostStateProvider>,
        playbackController: PlaybackController,
        clock: MonotonicClock,
        optionalPluginManager: Optional<PluginManager>,
        optionalSourceRegistry: Optional<SourceRegistry>,
    ) : this(
        uiAutomationEngine = uiAutomationEngine,
        diagnosticsCoordinator = diagnosticsCoordinator,
        hostStateProvider = optionalHostStateProvider.orElse(EmptyAutomationHostStateProvider),
        playbackController = playbackController,
        clock = clock,
        pluginManager = optionalPluginManager.orElse(null),
        sourceRegistry = optionalSourceRegistry.orElse(null),
    )

    override suspend fun runIntegrationCheck(
        request: PluginIntegrationCheckRequest,
    ): PluginIntegrationCheckOutcome {
        val startMono = clock.elapsedRealtimeMillis()
        if (AppPluginSelfHostedIntegrationChecks.supports(request.checkKind)) {
            return AppPluginSelfHostedIntegrationChecks.run(
                request = request,
                pluginManager = pluginManager,
                sourceRegistry = sourceRegistry,
                elapsedMs = { elapsedSince(startMono) },
            )
        }
        val targetId = resolveTargetId(request)
        val guardDecision = SelfElevationGuard.checkReadTarget(targetId).takeIf { !it.allowed }
            ?: SelfElevationGuard.checkAction(action = "goto", target = targetId, arguments = request.params)
        if (!guardDecision.allowed) {
            return PluginIntegrationCheckOutcome(
                ok = false,
                uiConsistent = false,
                durationMs = elapsedSince(startMono),
                failedStage = "self_elevation_guard",
                rootCauseCategory = PluginTestRootCauseCategory.UNVERIFIED_ROOT_CAUSE,
                errorCode = guardDecision.errorCode,
                message = guardDecision.reason ?: "Target '$targetId' is protected",
            )
        }

        val captureMode = normalizeCaptureMode(request.captureMode)
        val navExtras = buildNavigationExtras(request, captureMode)
        val observations = ArrayList<String>()
        val checks = ArrayList<PluginTestContractCheck>()
        var artifactUri: String? = null
        var navOk = false
        var errorCode: String? = null
        var errorMessage: String? = null

        if (captureMode == CAPTURE_OFF) {
            val navResult = runSuspendCatching {
                uiAutomationEngine.goto(targetId = targetId, extras = navExtras)
            }.getOrElse { err ->
                return failureOutcome(
                    startMono = startMono,
                    stage = "ui_navigation",
                    errorCode = "UI_NAVIGATION_ERROR",
                    message = err.message ?: err.javaClass.simpleName,
                    observations = observations,
                )
            }
            navOk = navResult.ok
            errorCode = navResult.errorCode
            errorMessage = navResult.message
            observations += "goto($targetId) ok=$navOk status=${navResult.navigationStatus}"
        } else {
            val startOutcome = runSuspendCatching {
                diagnosticsCoordinator.runOneShotGoto(targetId = targetId, extras = navExtras)
            }.getOrElse { err ->
                return failureOutcome(
                    startMono = startMono,
                    stage = "diagnostics_capture",
                    errorCode = "DIAGNOSTICS_CAPTURE_ERROR",
                    message = err.message ?: err.javaClass.simpleName,
                    observations = observations,
                )
            }
            when (startOutcome) {
                is DiagnosticsStartOutcome.Denied -> {
                    errorCode = startOutcome.errorCode
                    errorMessage = startOutcome.message
                    observations += "diagnostics($captureMode) denied: ${startOutcome.errorCode}"
                    checks += PluginTestContractCheck(
                        checkId = "diagnostics_capture_started",
                        passed = false,
                        expected = "diagnostics capture completed",
                        actual = "${startOutcome.errorCode}: ${startOutcome.message}",
                    )
                    return PluginIntegrationCheckOutcome(
                        ok = false,
                        uiConsistent = false,
                        durationMs = elapsedSince(startMono),
                        observations = observations,
                        contractChecks = checks,
                        failedStage = "diagnostics_capture",
                        rootCauseCategory = PluginTestRootCauseCategory.UI_OR_DATA_INCONSISTENCY,
                        errorCode = errorCode,
                        message = errorMessage,
                        verifiableFixHints = listOf(
                            "Ensure diagnostics & ui_read_nav scopes are enabled and no sensitive screen is active",
                        ),
                    )
                }
                is DiagnosticsStartOutcome.Completed -> {
                    val response = startOutcome.response
                    artifactUri = response.artifactUri.takeIf { it.isNotBlank() }
                    val navResult = response.navigationResult
                    navOk = response.ok && (navResult?.ok ?: true)
                    errorCode = response.errorCode ?: navResult?.errorCode
                    errorMessage = response.message ?: navResult?.message
                    observations += "diagnostics($captureMode) status=${response.captureStatus} nav=${response.navigationStatus} artifactReady=${response.artifactReady}"
                    checks += PluginTestContractCheck(
                        checkId = "diagnostics_artifact_correlated",
                        passed = !artifactUri.isNullOrBlank(),
                        expected = "non-blank diagnosticsArtifactUri",
                        actual = artifactUri ?: "none",
                    )
                }
            }
        }

        checks += PluginTestContractCheck(
            checkId = "ui_navigation_succeeded",
            passed = navOk,
            expected = "goto($targetId) succeeds",
            actual = if (navOk) "ok=true" else (errorCode ?: errorMessage ?: "ok=false"),
        )

        val visible = uiAutomationEngine.listVisible()
        val hostState = hostStateProvider.currentHostState()
        val routeObserved = visible.page ?: hostState.currentRoute
        observations += "visiblePage=${visible.page ?: "none"} hostRoute=${hostState.currentRoute ?: "none"} elements=${visible.elements.size}"

        var uiConsistent = navOk
        val fixHints = ArrayList<String>()

        when (request.checkKind) {
            CHECK_UI_PLAYBACK_SYNC -> {
                val pb = playbackController.playbackState.value
                val expectedState = resolveExpectedPlaybackLabel(pb.errorMessage != null, pb.isBuffering, pb.isPlaying, pb.currentSong != null || pb.hasQueue)
                val hostPlaybackState = hostState.playbackState
                val stateMatches = hostPlaybackState == null || hostPlaybackState == expectedState
                val expectedSongId = pb.currentSong?.id
                val hostSongId = hostState.extras[AppAutomationStateProvider.EXTRA_CURRENT_SONG_ID]
                val songMatches = expectedSongId == null || hostSongId == null || expectedSongId == hostSongId
                val noUnhandledError = pb.errorMessage == null
                val playbackConsistent = stateMatches && songMatches && noUnhandledError
                uiConsistent = uiConsistent && playbackConsistent
                checks += PluginTestContractCheck(
                    checkId = "ui_playback_state_consistent",
                    passed = playbackConsistent,
                    expected = "playbackState=$expectedState songId=${expectedSongId ?: "any"} error=none",
                    actual = "hostPlaybackState=${hostPlaybackState ?: "unset"} hostSongId=${hostSongId ?: "unset"} error=${pb.errorMessage ?: "none"}",
                )
                if (!playbackConsistent) {
                    fixHints += "PlaybackController state diverged from UI host state or reported an active playback error"
                }
            }
            else -> {
                val surfaceVisible = !routeObserved.isNullOrBlank() || visible.elements.isNotEmpty()
                val activeServer = hostState.activeServerId
                val serverMatches = activeServer.isNullOrBlank() ||
                    !activeServer.startsWith("plugin:") ||
                    activeServer == request.serverId
                val browseConsistent = surfaceVisible && serverMatches
                uiConsistent = uiConsistent && browseConsistent
                checks += PluginTestContractCheck(
                    checkId = "ui_surface_consistent",
                    passed = browseConsistent,
                    expected = "rendered route/elements present and active plugin matches ${request.serverId}",
                    actual = "route=${routeObserved ?: "none"} activeServer=${activeServer ?: "none"} elements=${visible.elements.size}",
                )
                if (!surfaceVisible) {
                    fixHints += "Ensure the target UI surface is attached and visible before running integration checks"
                }
                if (!serverMatches) {
                    fixHints += "Switch active source to '${request.serverId}' (currently '$activeServer')"
                }
            }
        }

        val overallOk = navOk && uiConsistent && checks.all { it.passed }
        return PluginIntegrationCheckOutcome(
            ok = overallOk,
            uiConsistent = uiConsistent,
            diagnosticsArtifactUri = artifactUri,
            durationMs = elapsedSince(startMono),
            observations = observations,
            contractChecks = checks,
            failedStage = if (overallOk) null else if (!navOk) "ui_navigation" else request.checkKind,
            rootCauseCategory = if (overallOk) null else PluginTestRootCauseCategory.UI_OR_DATA_INCONSISTENCY,
            errorCode = if (overallOk) null else errorCode,
            message = if (overallOk) {
                "Integration check '${request.checkKind}' verified on '$targetId'"
            } else {
                errorMessage ?: "UI/data consistency check failed for '${request.checkKind}'"
            },
            verifiableFixHints = fixHints,
        )
    }

    private fun resolveTargetId(request: PluginIntegrationCheckRequest): String {
        val explicitTarget = request.params["targetId"]?.trim()?.takeIf { it.isNotEmpty() }
        if (explicitTarget != null) return explicitTarget
        return when (request.checkKind) {
            CHECK_UI_BROWSE -> "library"
            CHECK_UI_SEARCH -> "search"
            CHECK_UI_PLAYBACK_SYNC -> if (request.params["verifyLyrics"].equals("true", ignoreCase = true)) {
                "player.lyrics"
            } else {
                "player"
            }
            else -> "library"
        }
    }

    private fun normalizeCaptureMode(raw: String?): String =
        when (raw?.trim()?.lowercase(Locale.ROOT)) {
            CAPTURE_OFF -> CAPTURE_OFF
            CAPTURE_TRACE -> CAPTURE_TRACE
            CAPTURE_SHOTS -> CAPTURE_SHOTS
            CAPTURE_VIDEO -> CAPTURE_VIDEO
            else -> CAPTURE_TRACE
        }

    private fun buildNavigationExtras(
        request: PluginIntegrationCheckRequest,
        captureMode: String,
    ): Map<String, String> = buildMap {
        put("capture", captureMode)
        put("requestId", "${request.requestId}_${request.stepId}")
        put("pluginId", request.pluginId)
        request.params["query"]?.trim()?.takeIf { it.isNotEmpty() }?.let { put("query", it) }
        request.params["sectionId"]?.trim()?.takeIf { it.isNotEmpty() }?.let { put("sectionId", it) }
    }

    private fun resolveExpectedPlaybackLabel(
        hasError: Boolean,
        isBuffering: Boolean,
        isPlaying: Boolean,
        hasItemOrQueue: Boolean,
    ): String = when {
        hasError -> AppAutomationStateProvider.PLAYBACK_STATE_ERROR
        isBuffering -> AppAutomationStateProvider.PLAYBACK_STATE_BUFFERING
        isPlaying -> AppAutomationStateProvider.PLAYBACK_STATE_PLAYING
        hasItemOrQueue -> AppAutomationStateProvider.PLAYBACK_STATE_PAUSED
        else -> AppAutomationStateProvider.PLAYBACK_STATE_IDLE
    }

    private fun failureOutcome(
        startMono: Long,
        stage: String,
        errorCode: String,
        message: String,
        observations: List<String>,
    ): PluginIntegrationCheckOutcome = PluginIntegrationCheckOutcome(
        ok = false,
        uiConsistent = false,
        durationMs = elapsedSince(startMono),
        observations = observations,
        failedStage = stage,
        rootCauseCategory = PluginTestRootCauseCategory.UI_OR_DATA_INCONSISTENCY,
        errorCode = errorCode,
        message = message,
    )

    private fun elapsedSince(startMono: Long): Long =
        (clock.elapsedRealtimeMillis() - startMono).coerceAtLeast(0L)

    companion object {
        const val CHECK_UI_BROWSE: String = "ui_browse_consistency"
        const val CHECK_UI_SEARCH: String = "ui_search_consistency"
        const val CHECK_UI_PLAYBACK_SYNC: String = "ui_playback_sync"

        private const val CAPTURE_OFF: String = "off"
        private const val CAPTURE_TRACE: String = "trace"
        private const val CAPTURE_SHOTS: String = "shots"
        private const val CAPTURE_VIDEO: String = "video"
    }
}
