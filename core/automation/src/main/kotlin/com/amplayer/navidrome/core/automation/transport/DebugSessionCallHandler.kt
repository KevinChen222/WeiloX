package com.amplayer.navidrome.core.automation.transport

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.AdbSessionControlResult
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.encodeToString

/**
 * Handles ADB `content call` session lifecycle methods (`session_status`, `start_session`,
 * `renew_session`, `stop_session`) routed from [DebugProviderDispatcher].
 */
@Singleton
class DebugSessionCallHandler @Inject constructor(
    private val sessionController: AdbPreAuthSessionController,
) {
    fun handle(
        normalizedMethod: String,
        arg: String?,
        extras: Map<String, String>,
    ): DispatchResult = when (normalizedMethod) {
        DebugProviderDispatcher.METHOD_SESSION_STATUS -> handleSessionStatus()
        DebugProviderDispatcher.METHOD_START_SESSION -> handleStartSession(extras)
        DebugProviderDispatcher.METHOD_RENEW_SESSION -> handleRenewSession(extras)
        DebugProviderDispatcher.METHOD_STOP_SESSION -> handleStopSession(arg, extras)
        else -> DebugProviderResponses.error(
            statusCode = DebugProviderResponses.HTTP_NOT_IMPLEMENTED,
            errorCode = AutomationErrorCodes.NOT_IMPLEMENTED,
            message = "Unsupported session call method: $normalizedMethod",
        )
    }

    private fun handleSessionStatus(): DispatchResult {
        val status = sessionController.sessionStatus()
        return DebugProviderResponses.ok(AutomationJson.encodeToString(status))
    }

    private fun handleStartSession(extras: Map<String, String>): DispatchResult {
        val durationMin = parseOptionalDurationMin(extras)
            ?: return invalidDurationError(extras[PARAM_DURATION_MIN])
        val parsedScopes = parseOptionalScopes(extras)
            ?: return invalidScopesError(extras[PARAM_SCOPES])
        return mapControlResult(
            sessionController.startSessionViaAdb(
                requestedDurationMin = durationMin.value,
                requestedScopes = parsedScopes.value,
            ),
        )
    }

    private fun handleRenewSession(extras: Map<String, String>): DispatchResult {
        val durationMin = parseOptionalDurationMin(extras)
            ?: return invalidDurationError(extras[PARAM_DURATION_MIN])
        return mapControlResult(
            sessionController.renewSessionViaAdb(requestedDurationMin = durationMin.value),
        )
    }

    private fun handleStopSession(arg: String?, extras: Map<String, String>): DispatchResult {
        val reason = extras[DebugProviderDispatcher.PARAM_REASON]?.trim()?.takeIf { it.isNotEmpty() }
            ?: arg?.trim()?.takeIf { it.isNotEmpty() }
            ?: AdbPreAuthSessionController.DEFAULT_STOP_REASON
        return mapControlResult(sessionController.stopSessionViaAdb(reason = reason))
    }

    private fun mapControlResult(result: AdbSessionControlResult): DispatchResult = when (result) {
        is AdbSessionControlResult.Success -> DebugProviderResponses.ok(
            AutomationJson.encodeToString(result.status),
        )
        is AdbSessionControlResult.Denied -> DebugProviderResponses.error(
            statusCode = result.statusCode,
            errorCode = result.errorCode,
            message = result.message,
        )
    }

    private data class OptionalValue<T>(val value: T?)

    private fun parseOptionalDurationMin(extras: Map<String, String>): OptionalValue<Int>? {
        val raw = extras[PARAM_DURATION_MIN]?.trim()
        if (raw.isNullOrEmpty()) return OptionalValue(null)
        val parsed = raw.toIntOrNull() ?: return null
        if (parsed <= 0) return null
        return OptionalValue(parsed)
    }

    private fun parseOptionalScopes(extras: Map<String, String>): OptionalValue<Set<AdbAutomationScope>>? {
        val raw = extras[PARAM_SCOPES]?.trim()
        if (raw.isNullOrEmpty()) return OptionalValue(null)
        val tokens = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        val resolved = LinkedHashSet<AdbAutomationScope>(tokens.size)
        for (token in tokens) {
            val scope = AdbAutomationScope.fromWireName(token) ?: return null
            resolved.add(scope)
        }
        return OptionalValue(resolved)
    }

    private fun invalidDurationError(raw: String?): DispatchResult = DebugProviderResponses.error(
        statusCode = DebugProviderResponses.HTTP_BAD_REQUEST,
        errorCode = AutomationErrorCodes.BAD_REQUEST,
        message = "Invalid durationMin value: '${raw.orEmpty()}'; expected a positive integer",
    )

    private fun invalidScopesError(raw: String?): DispatchResult = DebugProviderResponses.error(
        statusCode = DebugProviderResponses.HTTP_BAD_REQUEST,
        errorCode = AutomationErrorCodes.BAD_REQUEST,
        message = "Invalid scopes list: '${raw.orEmpty()}'; expected comma-separated scope wire names",
    )

    companion object {
        const val PARAM_DURATION_MIN: String = "durationMin"
        const val PARAM_SCOPES: String = "scopes"
    }
}
