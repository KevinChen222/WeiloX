package com.amplayer.navidrome.core.automation.transport

import com.amplayer.navidrome.core.automation.capture.ArtifactStreamOutcome
import com.amplayer.navidrome.core.automation.capture.RecordingUploadRegistration
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsSnapshotReader
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.protocol.AwaitResultOutcome
import com.amplayer.navidrome.core.automation.protocol.CancelRequestOutcome
import com.amplayer.navidrome.core.automation.protocol.DiagnosticsSourcesResponse
import com.amplayer.navidrome.core.automation.protocol.MutationStatus
import com.amplayer.navidrome.core.automation.protocol.RequestLifecycleState
import com.amplayer.navidrome.core.automation.protocol.RequestRegistrationResult
import com.amplayer.navidrome.core.automation.protocol.RequestsListResponse
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.SelfElevationGuard
import com.amplayer.navidrome.core.automation.spi.AutomationCommandExtension
import com.amplayer.navidrome.core.automation.spi.AutomationCommandRequest
import com.amplayer.navidrome.core.automation.spi.AutomationCommandResult
import com.amplayer.navidrome.core.automation.spi.AutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateProvider
import com.amplayer.navidrome.core.automation.spi.EmptyAutomationHostStateProvider
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsCorrelationContext
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.Optional
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString

/**
 * Pure, JVM-testable URI and `call` method router for the debug ADB ContentProvider.
 *
 * Enforces session liveness, independent scope checks, [SelfElevationGuard], and request
 * ID validation before delegating to host SPI extensions.
 */
@Singleton
class DebugProviderDispatcher private constructor(
    private val sessionManager: AdbAutomationSessionManager,
    private val lifecycleGuard: AutomationLifecycleGuard,
    private val requestRegistry: AutomationRequestRegistry,
    private val diagnosticsCatalog: AutomationDiagnosticsCatalog,
    private val hostStateProvider: AutomationHostStateProvider,
    private val commandExtensions: Set<AutomationCommandExtension>,
    private val sessionCallHandler: DebugSessionCallHandler?,
    private val navigationRouteHandler: DebugNavigationRouteHandler?,
    private val diagnosticsRouteHandler: DebugDiagnosticsRouteHandler?,
    private val toolInvokeHandler: DebugToolInvokeHandler?,
) {
    @Inject
    constructor(
        sessionManager: AdbAutomationSessionManager,
        lifecycleGuard: AutomationLifecycleGuard,
        requestRegistry: AutomationRequestRegistry,
        diagnosticsCatalog: AutomationDiagnosticsCatalog,
        optionalHostStateProvider: Optional<AutomationHostStateProvider>,
        commandExtensions: Set<@JvmSuppressWildcards AutomationCommandExtension>,
        sessionCallHandler: DebugSessionCallHandler,
        navigationRouteHandler: DebugNavigationRouteHandler,
        diagnosticsRouteHandler: DebugDiagnosticsRouteHandler,
        toolInvokeHandler: DebugToolInvokeHandler,
    ) : this(
        sessionManager, lifecycleGuard, requestRegistry, diagnosticsCatalog,
        optionalHostStateProvider.orElse(EmptyAutomationHostStateProvider),
        commandExtensions, sessionCallHandler, navigationRouteHandler, diagnosticsRouteHandler, toolInvokeHandler,
    )

    private val generatedRequestSeq = AtomicLong(0L)
    private val fallbackSnapshotReader by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        DiagnosticsSnapshotReader(diagnosticsCatalog)
    }

    suspend fun dispatchReadUri(
        rawPath: String,
        queryParams: Map<String, String> = emptyMap(),
    ): DispatchResult {
        val path = normalizePath(rawPath)
        return when {
            path == PATH_CAPABILITIES -> DebugProviderResponses.capabilities(
                session = sessionManager.currentSnapshot(),
                catalog = diagnosticsCatalog,
                extensions = commandExtensions,
            )
            path == PATH_STATE -> handleState(queryParams)
            path == PATH_REQUESTS -> handleRequests(queryParams)
            path == PATH_DIAGNOSTICS_SOURCES -> handleDiagnosticsSources()
            path.startsWith(PATH_RESULT_PREFIX) -> handleResult(path.removePrefix(PATH_RESULT_PREFIX), queryParams)
            diagnosticsRouteHandler?.handlesReadPath(path) == true -> diagnosticsRouteHandler.handleReadUri(path, queryParams)
            path.startsWith(PATH_DIAGNOSTICS_SNAPSHOT_PREFIX) -> handleDiagnosticsSnapshotFallback(path, queryParams)
            navigationRouteHandler?.handlesReadPath(path) == true -> navigationRouteHandler.handleReadUri(path, queryParams)
            else -> DebugProviderResponses.error(
                DebugProviderResponses.HTTP_NOT_FOUND, AutomationErrorCodes.NOT_FOUND, "Unknown automation read endpoint: $path",
            )
        }
    }

    fun isArtifactStreamPath(rawPath: String): Boolean =
        diagnosticsRouteHandler?.isArtifactStreamPath(normalizePath(rawPath)) == true

    fun parseShotWritePath(rawPath: String): ShotWriteTarget? =
        diagnosticsRouteHandler?.parseShotWritePath(normalizePath(rawPath))

    fun parseRecordingWritePath(rawPath: String): String? =
        diagnosticsRouteHandler?.parseRecordingWritePath(normalizePath(rawPath))

    fun registerRecordingUpload(requestId: String): RecordingUploadRegistration =
        diagnosticsRouteHandler?.registerRecordingUpload(requestId) ?: RecordingUploadRegistration.Rejected(
            DebugProviderResponses.HTTP_NOT_IMPLEMENTED, AutomationErrorCodes.NOT_IMPLEMENTED,
            "Diagnostics recording upload handler is unavailable",
        )

    suspend fun handleWriteRecording(requestId: String, inputStream: InputStream): DispatchResult =
        diagnosticsRouteHandler?.handleWriteRecording(requestId, inputStream) ?: DebugProviderResponses.error(
            DebugProviderResponses.HTTP_NOT_IMPLEMENTED, AutomationErrorCodes.NOT_IMPLEMENTED,
            "Diagnostics recording upload handler is unavailable", requestId,
        )

    suspend fun streamArtifactZip(rawPath: String, outputStream: OutputStream): ArtifactStreamOutcome {
        val handler = diagnosticsRouteHandler ?: return ArtifactStreamOutcome.Error(
            DebugProviderResponses.HTTP_NOT_IMPLEMENTED, AutomationErrorCodes.NOT_IMPLEMENTED,
            "Diagnostics artifact handler is unavailable",
        )
        val requestId = handler.parseArtifactRequestId(normalizePath(rawPath)) ?: return ArtifactStreamOutcome.Error(
            DebugProviderResponses.HTTP_BAD_REQUEST, AutomationErrorCodes.BAD_REQUEST, "Invalid artifact path: $rawPath",
        )
        return handler.streamArtifactZip(requestId, outputStream)
    }

    suspend fun handleWriteShot(requestId: String, node: Int, inputStream: InputStream): DispatchResult =
        diagnosticsRouteHandler?.handleWriteShot(requestId, node, inputStream) ?: DebugProviderResponses.error(
            DebugProviderResponses.HTTP_NOT_IMPLEMENTED, AutomationErrorCodes.NOT_IMPLEMENTED,
            "Diagnostics shot upload handler is unavailable", requestId,
        )

    suspend fun dispatchCall(
        method: String,
        arg: String? = null,
        extras: Map<String, String> = emptyMap(),
    ): DispatchResult {
        val decoded = AutomationArgsDecoder.expandCallExtras(extras)
        if (decoded is AutomationArgsDecoder.DecodeResult.Invalid) return badRequestError(decoded.errorCode, decoded.message)
        val resolvedExtras = (decoded as AutomationArgsDecoder.DecodeResult.Expanded).extras
        val normalizedMethod = method.trim().lowercase(Locale.ROOT)
        if (normalizedMethod in SESSION_CALL_METHODS) {
            val handler = sessionCallHandler ?: return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_NOT_IMPLEMENTED, AutomationErrorCodes.NOT_IMPLEMENTED, "Session control handler is unavailable",
            )
            return handler.handle(normalizedMethod, arg, resolvedExtras)
        }
        val session = sessionManager.currentSnapshot()
        if (!session.isActive) {
            return forbiddenError(AutomationErrorCodes.SESSION_INACTIVE, "ADB automation session is inactive or expired")
        }
        return when {
            normalizedMethod == METHOD_CANCEL -> handleCancelCall(arg, resolvedExtras)
            diagnosticsRouteHandler?.handlesCallMethod(normalizedMethod, resolvedExtras) == true ->
                diagnosticsRouteHandler.handleCall(normalizedMethod, arg, resolvedExtras)
            normalizedMethod == METHOD_ACT -> handleActCall(session, arg, resolvedExtras)
            normalizedMethod == METHOD_INVOKE -> toolInvokeHandler?.handleInvoke(session, arg, resolvedExtras)
                ?: DebugProviderResponses.error(
                    DebugProviderResponses.HTTP_NOT_IMPLEMENTED, AutomationErrorCodes.NOT_IMPLEMENTED, "Tool invoke handler is unavailable",
                )
            navigationRouteHandler?.handlesCallMethod(normalizedMethod) == true ->
                navigationRouteHandler.handleCall(normalizedMethod, arg, resolvedExtras)
            else -> DebugProviderResponses.error(
                DebugProviderResponses.HTTP_NOT_IMPLEMENTED, AutomationErrorCodes.NOT_IMPLEMENTED,
                "Unsupported automation call method: $method",
            )
        }
    }

    private fun handleState(queryParams: Map<String, String>): DispatchResult {
        val session = requireActiveScope(AdbAutomationScope.UI_READ_NAV)
            ?: return sessionOrScopeError(AdbAutomationScope.UI_READ_NAV)
        val requestedTarget = queryParams[PARAM_TARGET]?.trim()?.takeIf { it.isNotEmpty() }
        if (requestedTarget != null) {
            val check = SelfElevationGuard.checkReadTarget(requestedTarget)
            if (!check.allowed) {
                return forbiddenError(check.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN, check.reason ?: "Target read is forbidden")
            }
        }
        return DebugProviderResponses.state(session, lifecycleGuard.state.value, hostStateProvider.currentHostState(), requestRegistry.activeCount())
    }

    private fun handleRequests(queryParams: Map<String, String>): DispatchResult {
        requireActiveWithAnyScope() ?: return sessionOrScopeError(requiredScope = null)
        val limit = queryParams[PARAM_LIMIT]?.toIntOrNull() ?: AutomationRequestRegistry.DEFAULT_LIST_LIMIT
        val list = requestRegistry.listRequests(limit)
        return DebugProviderResponses.ok(
            AutomationJson.encodeToString(RequestsListResponse(totalCount = list.size, requests = list)),
        )
    }

    private suspend fun handleResult(requestId: String, queryParams: Map<String, String>): DispatchResult {
        requireActiveWithAnyScope() ?: return sessionOrScopeError(requiredScope = null)
        val idCheck = AdbCallerGuard.validateRequestId(requestId)
        if (idCheck is RequestIdValidationResult.Invalid) return badRequestError(idCheck.errorCode, idCheck.reason)
        val waitMs = queryParams[PARAM_WAIT_MS]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        return when (val outcome = requestRegistry.awaitResultJson(requestId, waitMs)) {
            is AwaitResultOutcome.Ready -> DebugProviderResponses.ok(outcome.resultJson)
            is AwaitResultOutcome.Pending -> DebugProviderResponses.error(
                DebugProviderResponses.HTTP_ACCEPTED, AutomationErrorCodes.RESULT_NOT_READY,
                "Request '$requestId' is currently ${outcome.summary.state.name.lowercase(Locale.ROOT)}", requestId, retryable = true,
            )
            AwaitResultOutcome.NotFound -> toolInvokeHandler?.lookupLedgerResult(requestId)
                ?: DebugProviderResponses.error(
                    DebugProviderResponses.HTTP_NOT_FOUND, AutomationErrorCodes.REQUEST_NOT_FOUND,
                    "No automation request found for id '$requestId'", requestId,
                )
        }
    }

    private fun handleDiagnosticsSources(): DispatchResult {
        requireActiveScope(AdbAutomationScope.DIAGNOSTICS) ?: return sessionOrScopeError(AdbAutomationScope.DIAGNOSTICS)
        val response = DiagnosticsSourcesResponse(activeGateMask = DiagnosticsGate.activeMask, sources = DebugProviderResponses.diagnosticsSourceDtos(diagnosticsCatalog))
        return DebugProviderResponses.ok(AutomationJson.encodeToString(response))
    }

    private suspend fun handleDiagnosticsSnapshotFallback(path: String, queryParams: Map<String, String>): DispatchResult {
        requireActiveScope(AdbAutomationScope.DIAGNOSTICS) ?: return sessionOrScopeError(AdbAutomationScope.DIAGNOSTICS)
        val sourceId = path.removePrefix(PATH_DIAGNOSTICS_SNAPSHOT_PREFIX).trim()
        val corrId = queryParams[DiagnosticsSnapshotReader.ARG_CORRELATION_ID] ?: queryParams[PARAM_REQUEST_ID]
        val maxBytes = queryParams[DiagnosticsSnapshotReader.ARG_MAX_BYTES]?.trim()?.toIntOrNull()
            ?: DiagnosticsSource.DEFAULT_MAX_SNAPSHOT_BYTES
        return DebugDiagnosticsRouteHandler.toSnapshotDispatchResult(fallbackSnapshotReader.readSnapshot(sourceId, corrId, maxBytes))
    }

    private fun handleCancelCall(arg: String?, extras: Map<String, String>): DispatchResult {
        val rawId = arg?.trim()?.takeIf { it.isNotEmpty() } ?: extras[PARAM_REQUEST_ID]?.trim()
        val idCheck = AdbCallerGuard.validateRequestId(rawId)
        if (idCheck is RequestIdValidationResult.Invalid) return badRequestError(idCheck.errorCode, idCheck.reason)
        val validId = (idCheck as RequestIdValidationResult.Valid).requestId
        val reason = extras[PARAM_REASON]?.trim()?.takeIf { it.isNotEmpty() } ?: "cancelled_by_caller"
        diagnosticsRouteHandler?.cancelSession(validId, reason)
        return when (val outcome = requestRegistry.cancel(validId, reason = reason)) {
            CancelRequestOutcome.NotFound -> DebugProviderResponses.error(
                DebugProviderResponses.HTTP_NOT_FOUND, AutomationErrorCodes.REQUEST_NOT_FOUND,
                "No automation request found for id '$validId'", validId,
            )
            is CancelRequestOutcome.Cancelled -> {
                lifecycleGuard.endNavigation(validId); lifecycleGuard.endVisualCapture(validId)
                DebugProviderResponses.cancel(validId, cancelled = true, state = outcome.summary.state, message = reason)
            }
            is CancelRequestOutcome.PreservedCommitted ->
                DebugProviderResponses.cancel(validId, false, outcome.summary.state, "Committed mutation result preserved")
            is CancelRequestOutcome.AwaitingConfirmationPreserved ->
                DebugProviderResponses.cancel(validId, false, outcome.summary.state, "Pending user confirmation preserved")
            is CancelRequestOutcome.AlreadyTerminal ->
                DebugProviderResponses.cancel(validId, false, outcome.summary.state, "Request already in terminal state")
        }
    }

    private suspend fun handleActCall(
        session: AdbSessionSnapshot,
        arg: String?,
        extras: Map<String, String>,
    ): DispatchResult {
        val rawArg = arg?.trim()?.takeIf { it.isNotEmpty() }
        val explicitTarget = extras[PARAM_TARGET]?.trim()?.takeIf { it.isNotEmpty() }
            ?: extras[PARAM_TARGET_ID]?.trim()?.takeIf { it.isNotEmpty() }
        val explicitAction = extras[PARAM_ACTION]?.trim()?.takeIf { it.isNotEmpty() }
        val target = explicitTarget ?: rawArg
        val action = when {
            explicitAction != null -> explicitAction
            rawArg != null && explicitTarget != null -> rawArg
            target != null -> DEFAULT_ACT_ACTION
            else -> ""
        }
        if (action.isEmpty() && target == null) {
            return badRequestError(
                AutomationErrorCodes.BAD_REQUEST,
                "Automation 'act' call requires a target (pass --arg <targetId>) or action",
            )
        }
        val elevationCheck = SelfElevationGuard.checkAction(action = action, target = target, arguments = extras)
        if (!elevationCheck.allowed) {
            return forbiddenError(elevationCheck.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN, elevationCheck.reason ?: "Self-elevation action forbidden")
        }
        if (rawArg != null && rawArg != target && rawArg != action) {
            val argCheck = SelfElevationGuard.checkAction(action = rawArg, target = rawArg, arguments = extras)
            if (!argCheck.allowed) {
                return forbiddenError(argCheck.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN, argCheck.reason ?: "Self-elevation action forbidden")
            }
        }

        val callerRequestId = extras[PARAM_REQUEST_ID]?.trim()?.takeIf { it.isNotEmpty() }
        if (callerRequestId != null) {
            val idCheck = AdbCallerGuard.validateRequestId(callerRequestId)
            if (idCheck is RequestIdValidationResult.Invalid) return badRequestError(idCheck.errorCode, idCheck.reason)
        }

        if (AdbAutomationScope.UI_ACT !in session.grantedScopes) {
            return forbiddenError(AutomationErrorCodes.SCOPE_DENIED, "Missing required scope: ${AdbAutomationScope.UI_ACT.wireName}", callerRequestId)
        }

        val extension = commandExtensions.firstOrNull { action in it.supportedActions }
        if (extension == null) {
            return navigationRouteHandler?.handleAct(target, action, extras)
                ?: DebugProviderResponses.error(
                    DebugProviderResponses.HTTP_NOT_IMPLEMENTED, AutomationErrorCodes.NOT_IMPLEMENTED,
                    "No automation command extension handles action '$action'", callerRequestId,
                )
        }

        val missingScopes = (extension.requiredScopes + AdbAutomationScope.UI_ACT) - session.grantedScopes
        if (missingScopes.isNotEmpty()) {
            return forbiddenError(
                AutomationErrorCodes.SCOPE_DENIED,
                "Missing required scope(s): ${missingScopes.joinToString(",") { it.wireName }}", callerRequestId,
            )
        }
        return executeExtension(extension, action, target, callerRequestId, extras)
    }

    private suspend fun executeExtension(
        extension: AutomationCommandExtension,
        action: String,
        target: String?,
        callerRequestId: String?,
        extras: Map<String, String>,
    ): DispatchResult {
        val requestId = callerRequestId ?: "act-${generatedRequestSeq.incrementAndGet()}"
        when (requestRegistry.register(requestId, operation = "$METHOD_ACT:$action")) {
            is RequestRegistrationResult.Conflict -> return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_CONFLICT, AutomationErrorCodes.REQUEST_CONFLICT, "Duplicate requestId '$requestId'", requestId,
            )
            is RequestRegistrationResult.CapacityExceeded -> return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_TOO_MANY_REQUESTS, AutomationErrorCodes.REGISTRY_FULL, "Automation request registry is full", requestId, retryable = true,
            )
            is RequestRegistrationResult.Registered -> Unit
        }

        requestRegistry.markRunning(requestId)
        val request = AutomationCommandRequest(requestId, METHOD_ACT, action, target, extras)
        val result = withContext(DiagnosticsCorrelationContext(requestId)) { runSuspendCatching { extension.execute(request) } }
        return result.fold(
            onSuccess = { recordCommandOutcome(requestId, it) },
            onFailure = { err ->
                val msg = err.message ?: "Automation command execution failed"
                requestRegistry.completeFailure(requestId, AutomationErrorCodes.EXECUTION_FAILED, msg, state = RequestLifecycleState.FAILED)
                DebugProviderResponses.error(DebugProviderResponses.HTTP_INTERNAL_ERROR, AutomationErrorCodes.EXECUTION_FAILED, msg, requestId)
            },
        )
    }

    private fun recordCommandOutcome(requestId: String, outcome: AutomationCommandResult): DispatchResult = when {
        outcome.awaitingUserConfirmation -> {
            lifecycleGuard.beginAwaitingUserConfirmation(requestId)
            requestRegistry.markAwaitingUserConfirmation(requestId = requestId, message = outcome.message)
            DispatchResult(
                ok = outcome.ok,
                statusCode = DebugProviderResponses.HTTP_ACCEPTED,
                json = outcome.payloadJson,
                errorCode = outcome.errorCode,
            )
        }
        outcome.ok -> {
            val mutationStatus = if (outcome.mutationCommitted) {
                lifecycleGuard.recordCommittedMutation(requestId)
                MutationStatus.COMMITTED
            } else {
                MutationStatus.NONE
            }
            requestRegistry.completeSuccess(
                requestId = requestId,
                resultJson = outcome.payloadJson,
                mutationStatus = mutationStatus,
                committedTargetKind = outcome.committedTargetKind,
                committedSanitizedSummary = outcome.committedSanitizedSummary,
            )
            DebugProviderResponses.ok(outcome.payloadJson)
        }
        else -> {
            val code = outcome.errorCode ?: AutomationErrorCodes.EXECUTION_FAILED
            requestRegistry.completeFailure(
                requestId = requestId,
                errorCode = code,
                message = outcome.message ?: "Automation command failed",
                resultJson = outcome.payloadJson,
            )
            DispatchResult(
                ok = false,
                statusCode = DebugProviderResponses.HTTP_BAD_REQUEST,
                json = outcome.payloadJson,
                errorCode = code,
            )
        }
    }

    private fun requireActiveScope(scope: AdbAutomationScope): AdbSessionSnapshot? {
        val session = sessionManager.currentSnapshot()
        return if (session.isActive && scope in session.grantedScopes) session else null
    }

    private fun requireActiveWithAnyScope(): AdbSessionSnapshot? {
        val session = sessionManager.currentSnapshot()
        return if (session.isActive && session.grantedScopes.isNotEmpty()) session else null
    }

    private fun sessionOrScopeError(requiredScope: AdbAutomationScope?): DispatchResult {
        val session = sessionManager.currentSnapshot()
        return if (!session.isActive) {
            forbiddenError(AutomationErrorCodes.SESSION_INACTIVE, "ADB automation session is inactive or expired")
        } else {
            val msg = requiredScope?.let { "Missing required scope: ${it.wireName}" }
                ?: "Active session has no granted scopes"
            forbiddenError(AutomationErrorCodes.SCOPE_DENIED, msg)
        }
    }

    private fun badRequestError(errorCode: String, message: String): DispatchResult =
        DebugProviderResponses.error(DebugProviderResponses.HTTP_BAD_REQUEST, errorCode, message)

    private fun forbiddenError(errorCode: String, message: String, requestId: String? = null): DispatchResult =
        DebugProviderResponses.error(DebugProviderResponses.HTTP_FORBIDDEN, errorCode, message, requestId)

    companion object {
        const val PATH_CAPABILITIES: String = "/v1/capabilities"
        const val PATH_STATE: String = "/v1/state"
        const val PATH_REQUESTS: String = "/v1/requests"
        const val PATH_RESULT_PREFIX: String = "/v1/result/"
        const val PATH_DIAGNOSTICS_SOURCES: String = "/v1/diagnostics/sources"
        const val PATH_DIAGNOSTICS_SNAPSHOT_PREFIX: String = DebugDiagnosticsRouteHandler.PATH_DIAGNOSTICS_SNAPSHOT_PREFIX

        const val METHOD_ACT: String = "act"
        const val METHOD_CANCEL: String = "cancel"
        const val METHOD_INVOKE: String = "invoke"
        const val METHOD_SESSION_STATUS: String = "session_status"
        const val METHOD_START_SESSION: String = "start_session"
        const val METHOD_RENEW_SESSION: String = "renew_session"
        const val METHOD_STOP_SESSION: String = "stop_session"
        const val DEFAULT_ACT_ACTION: String = "click"

        const val PARAM_TARGET: String = "target"
        const val PARAM_TARGET_ID: String = "targetId"
        const val PARAM_ACTION: String = "action"
        const val PARAM_REQUEST_ID: String = "requestId"
        const val PARAM_REASON: String = "reason"
        const val PARAM_LIMIT: String = "limit"
        const val PARAM_WAIT_MS: String = "waitMs"

        private val SESSION_CALL_METHODS: Set<String> = setOf(
            METHOD_SESSION_STATUS, METHOD_START_SESSION, METHOD_RENEW_SESSION, METHOD_STOP_SESSION,
        )

        val SUPPORTED_ENDPOINTS: List<String> = listOf(
            PATH_CAPABILITIES, PATH_STATE, PATH_REQUESTS, "/v1/result/<id>",
            PATH_DIAGNOSTICS_SOURCES, "/v1/diagnostics/snapshot/<sourceId>",
            "/v1/ready/<requestId>", "/v1/next-shot/<requestId>", "/v1/done/<id>",
            "/v1/artifacts/<requestId>", "/v1/shots/<requestId>/<node>", "/v1/recording/<id>",
            DebugNavigationRouteHandler.PATH_TARGETS, "/v1/targets/<targetId>",
            DebugNavigationRouteHandler.PATH_VISIBLE, "/v1/children/<parentId>",
            DebugNavigationRouteHandler.PATH_ACTIONS, DebugNavigationRouteHandler.PATH_TOOLS,
        )

        val SUPPORTED_METHODS: List<String> = listOf(
            METHOD_ACT, METHOD_CANCEL, METHOD_INVOKE,
            DebugDiagnosticsRouteHandler.METHOD_PREPARE, DebugDiagnosticsRouteHandler.METHOD_START,
            DebugNavigationRouteHandler.METHOD_PLAN, DebugNavigationRouteHandler.METHOD_GOTO,
            DebugNavigationRouteHandler.METHOD_WAIT, DebugNavigationRouteHandler.METHOD_ASSERT,
            METHOD_SESSION_STATUS, METHOD_START_SESSION, METHOD_RENEW_SESSION, METHOD_STOP_SESSION,
        )

        fun normalizePath(rawPath: String?): String {
            val trimmed = rawPath?.trim().orEmpty()
            if (trimmed.isEmpty()) return "/"
            val withLeading = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
            return if (withLeading.length > 1 && withLeading.endsWith("/")) withLeading.trimEnd('/') else withLeading
        }

        fun createForTesting(
            sessionManager: AdbAutomationSessionManager,
            lifecycleGuard: AutomationLifecycleGuard,
            requestRegistry: AutomationRequestRegistry,
            diagnosticsCatalog: AutomationDiagnosticsCatalog = object : AutomationDiagnosticsCatalog {
                override fun listSources(): List<DiagnosticsSource> = emptyList()
            },
            hostStateProvider: AutomationHostStateProvider = EmptyAutomationHostStateProvider,
            commandExtensions: Set<AutomationCommandExtension> = emptySet(),
            sessionCallHandler: DebugSessionCallHandler? = null,
            navigationRouteHandler: DebugNavigationRouteHandler? = null,
            diagnosticsRouteHandler: DebugDiagnosticsRouteHandler? = null,
            toolInvokeHandler: DebugToolInvokeHandler? = null,
        ): DebugProviderDispatcher = DebugProviderDispatcher(
            sessionManager, lifecycleGuard, requestRegistry, diagnosticsCatalog,
            hostStateProvider, commandExtensions, sessionCallHandler, navigationRouteHandler, diagnosticsRouteHandler, toolInvokeHandler,
        )
    }
}
