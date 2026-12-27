package com.amplayer.navidrome.core.automation.transport

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorResponse
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.CancelRequestResponse
import com.amplayer.navidrome.core.automation.protocol.CapabilitiesResponse
import com.amplayer.navidrome.core.automation.protocol.CaptureStatus
import com.amplayer.navidrome.core.automation.protocol.DiagnosticsSourceSummaryDto
import com.amplayer.navidrome.core.automation.protocol.MutationStatus
import com.amplayer.navidrome.core.automation.protocol.NavigationStatus
import com.amplayer.navidrome.core.automation.protocol.RequestLifecycleState
import com.amplayer.navidrome.core.automation.protocol.StateResponse
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleState
import com.amplayer.navidrome.core.automation.spi.AutomationCommandExtension
import com.amplayer.navidrome.core.automation.spi.AutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateSnapshot
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import kotlinx.serialization.encodeToString

/**
 * Normalized response produced by [DebugProviderDispatcher].
 */
data class DispatchResult(
    val ok: Boolean,
    val statusCode: Int,
    val json: String,
    val errorCode: String? = null,
    val contentType: String = CONTENT_TYPE_JSON,
) {
    companion object {
        const val CONTENT_TYPE_JSON: String = "application/json"
        const val CONTENT_TYPE_TEXT_PLAIN: String = "text/plain; charset=utf-8"
        const val CONTENT_TYPE_ZIP: String = "application/zip"
    }
}

internal object DebugProviderResponses {
    const val HTTP_OK: Int = 200
    const val HTTP_ACCEPTED: Int = 202
    const val HTTP_BAD_REQUEST: Int = 400
    const val HTTP_FORBIDDEN: Int = 403
    const val HTTP_NOT_FOUND: Int = 404
    const val HTTP_CONFLICT: Int = 409
    const val HTTP_TOO_MANY_REQUESTS: Int = 429
    const val HTTP_INTERNAL_ERROR: Int = 500
    const val HTTP_NOT_IMPLEMENTED: Int = 501

    fun ok(json: String, statusCode: Int = HTTP_OK): DispatchResult =
        DispatchResult(ok = true, statusCode = statusCode, json = json)

    fun plainText(text: String, statusCode: Int = HTTP_OK): DispatchResult = DispatchResult(
        ok = true,
        statusCode = statusCode,
        json = text,
        contentType = DispatchResult.CONTENT_TYPE_TEXT_PLAIN,
    )

    fun error(
        statusCode: Int,
        errorCode: String,
        message: String,
        requestId: String? = null,
        category: String? = null,
        retryable: Boolean = false,
    ): DispatchResult = DispatchResult(
        ok = false,
        statusCode = statusCode,
        json = AutomationJson.encodeToString(
            AutomationErrorResponse(
                errorCode = errorCode,
                message = message,
                requestId = requestId,
                category = category,
                retryable = retryable,
            ),
        ),
        errorCode = errorCode,
    )

    fun cancel(
        requestId: String,
        cancelled: Boolean,
        state: RequestLifecycleState,
        message: String,
    ): DispatchResult = ok(
        AutomationJson.encodeToString(
            CancelRequestResponse(
                requestId = requestId,
                cancelled = cancelled,
                state = state,
                message = message,
            ),
        ),
    )

    fun capabilities(
        session: AdbSessionSnapshot,
        catalog: AutomationDiagnosticsCatalog,
        extensions: Set<AutomationCommandExtension>,
    ): DispatchResult {
        val canListDiagnostics = session.isActive &&
            (AdbAutomationScope.DIAGNOSTICS in session.grantedScopes ||
                AdbAutomationScope.UI_READ_NAV in session.grantedScopes)
        val response = CapabilitiesResponse(
            sessionActive = session.isActive,
            sessionId = if (session.isActive) session.sessionId else null,
            remainingDurationMs = session.remainingDurationMs,
            grantedScopes = session.grantedScopes.map { it.wireName }.sorted(),
            supportedEndpoints = DebugProviderDispatcher.SUPPORTED_ENDPOINTS,
            supportedMethods = DebugProviderDispatcher.SUPPORTED_METHODS,
            mcpBridgeEnabled = session.mcpBridgeEnabled,
            diagnosticsGateMask = DiagnosticsGate.activeMask,
            diagnosticsSources = if (canListDiagnostics) diagnosticsSourceDtos(catalog) else emptyList(),
            extensions = if (session.isActive) extensions.map { it.extensionId }.sorted() else emptyList(),
        )
        return ok(AutomationJson.encodeToString(response))
    }

    fun state(
        session: AdbSessionSnapshot,
        lifecycle: AutomationLifecycleState,
        host: AutomationHostStateSnapshot,
        activeRequestCount: Int,
    ): DispatchResult {
        val response = StateResponse(
            sessionActive = session.isActive,
            remainingDurationMs = session.remainingDurationMs,
            grantedScopes = session.grantedScopes.map { it.wireName }.sorted(),
            isForeground = lifecycle.isForeground,
            hasWindowFocus = lifecycle.hasWindowFocus,
            isKeyguardLocked = lifecycle.isKeyguardLocked,
            isInteractive = lifecycle.isInteractive,
            sensitiveScreenActive = lifecycle.isSensitiveScreenActive,
            awaitingUserConfirmationCount = lifecycle.awaitingUserConfirmationCount,
            navigationStatus = if (lifecycle.activeNavigationRequestIds.isNotEmpty()) {
                NavigationStatus.RUNNING
            } else {
                NavigationStatus.IDLE
            },
            captureStatus = when {
                lifecycle.isSensitiveScreenActive -> CaptureStatus.BLOCKED_SENSITIVE
                lifecycle.activeVisualCaptureRequestIds.isNotEmpty() -> CaptureStatus.CAPTURING
                else -> CaptureStatus.IDLE
            },
            mutationStatus = when {
                lifecycle.awaitingUserConfirmationCount > 0 -> MutationStatus.AWAITING_CONFIRMATION
                lifecycle.committedMutationRequestIds.isNotEmpty() -> MutationStatus.COMMITTED_PRESERVED
                else -> MutationStatus.NONE
            },
            currentRoute = host.currentRoute,
            activeServerId = host.activeServerId,
            playbackState = host.playbackState,
            activeRequestCount = activeRequestCount,
            positionMs = host.details?.positionMs,
            durationMs = host.details?.durationMs,
            bufferedPositionMs = host.details?.bufferedPositionMs,
            playbackSpeed = host.details?.playbackSpeed,
            currentTrackTitle = host.details?.currentTrackTitle,
            currentTrackArtist = host.details?.currentTrackArtist,
            currentAlbumTitle = host.details?.currentAlbumTitle,
            shuffleEnabled = host.details?.shuffleEnabled,
            repeatMode = host.details?.repeatMode,
            autoplayEnabled = host.details?.autoplayEnabled,
            isFavorite = host.details?.isFavorite,
            activeOverlay = host.details?.activeOverlay,
            lyricsOffsetMs = host.details?.lyricsOffsetMs,
            lyricsBlurEnabled = host.details?.lyricsBlurEnabled,
            lyricsImmersive = host.details?.lyricsImmersive,
            lyricsShowTranslation = host.details?.lyricsShowTranslation,
            lyricsShowRomanization = host.details?.lyricsShowRomanization,
            lyricsHasTranslation = host.details?.lyricsHasTranslation,
            lyricsHasRomanization = host.details?.lyricsHasRomanization,
            lyricsHasFurigana = host.details?.lyricsHasFurigana,
            activeAudioFocus = host.details?.activeAudioFocus,
            hostExtras = host.extras,
        )
        return ok(AutomationJson.encodeToString(response))
    }

    fun diagnosticsSourceDtos(catalog: AutomationDiagnosticsCatalog): List<DiagnosticsSourceSummaryDto> =
        catalog.listSources().map { source ->
            val d = source.descriptor
            DiagnosticsSourceSummaryDto(
                id = d.id,
                domain = d.domain,
                gateBit = d.gateBit,
                active = source.isActive(),
                summary = d.summary,
                redactionPolicy = d.redactionPolicy,
                schemaVersion = d.schemaVersion,
            )
        }
}
