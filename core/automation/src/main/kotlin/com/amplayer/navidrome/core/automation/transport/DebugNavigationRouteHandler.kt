package com.amplayer.navidrome.core.automation.transport

import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiNavigationResult
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.registry.ActionRegistry
import com.amplayer.navidrome.core.automation.registry.ToolRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.SelfElevationGuard
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.encodeToString

/**
 * Handles UI discovery read routes (`/v1/targets`, `/v1/targets/<targetId>`, `/v1/visible`,
 * `/v1/children/<parentId>`) and navigation call methods (`plan`, `goto`, `wait`, `assert`, `act`)
 * on behalf of [DebugProviderDispatcher].
 */
@Singleton
class DebugNavigationRouteHandler @Inject constructor(
    private val sessionManager: AdbAutomationSessionManager,
    private val engine: UiAutomationEngine,
    private val actionRegistry: ActionRegistry,
    private val toolRegistry: ToolRegistry,
) {
    constructor(
        sessionManager: AdbAutomationSessionManager,
        engine: UiAutomationEngine,
    ) : this(sessionManager, engine, ActionRegistry.Empty, ToolRegistry.Empty)

    fun handlesReadPath(path: String): Boolean =
        path == PATH_TARGETS ||
            path.startsWith(PATH_TARGETS_PREFIX) ||
            path == PATH_VISIBLE ||
            path.startsWith(PATH_CHILDREN_PREFIX) ||
            path == PATH_ACTIONS ||
            path == PATH_TOOLS

    fun handlesCallMethod(normalizedMethod: String): Boolean =
        normalizedMethod in NAVIGATION_CALL_METHODS

    suspend fun handleReadUri(
        path: String,
        queryParams: Map<String, String>,
    ): DispatchResult {
        if (path == PATH_TOOLS) {
            val anyScopeError = checkAnyActiveScope()
            if (anyScopeError != null) return anyScopeError
            return DebugProviderResponses.ok(AutomationJson.encodeToString(toolRegistry.toCatalogResponse()))
        }
        val scopeError = checkScope(AdbAutomationScope.UI_READ_NAV)
        if (scopeError != null) return scopeError

        return when {
            path == PATH_ACTIONS -> DebugProviderResponses.ok(
                AutomationJson.encodeToString(actionRegistry.toCatalogResponse()),
            )
            path == PATH_TARGETS -> {
                val query = queryParams[PARAM_QUERY]
                val cursor = queryParams[PARAM_CURSOR]
                val limit = queryParams[PARAM_LIMIT]?.toIntOrNull()
                DebugProviderResponses.ok(
                    AutomationJson.encodeToString(engine.listTargets(query, cursor, limit)),
                )
            }
            path.startsWith(PATH_TARGETS_PREFIX) -> {
                val targetId = path.removePrefix(PATH_TARGETS_PREFIX).trim()
                if (targetId.isEmpty()) {
                    return DebugProviderResponses.error(
                        DebugProviderResponses.HTTP_BAD_REQUEST,
                        AutomationErrorCodes.BAD_REQUEST,
                        "Target identifier must not be empty",
                    )
                }
                val readCheck = SelfElevationGuard.checkReadTarget(targetId)
                if (!readCheck.allowed) {
                    return DebugProviderResponses.error(
                        DebugProviderResponses.HTTP_FORBIDDEN,
                        readCheck.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                        readCheck.reason ?: "Target read is forbidden",
                    )
                }
                val detail = engine.describeTarget(targetId)
                    ?: return DebugProviderResponses.error(
                        DebugProviderResponses.HTTP_NOT_FOUND,
                        UiNavErrorCodes.TARGET_NOT_FOUND,
                        "Unknown UI target '$targetId'",
                    )
                DebugProviderResponses.ok(AutomationJson.encodeToString(detail))
            }
            path == PATH_VISIBLE -> DebugProviderResponses.ok(
                AutomationJson.encodeToString(engine.listVisible()),
            )
            path.startsWith(PATH_CHILDREN_PREFIX) -> {
                val parentId = path.removePrefix(PATH_CHILDREN_PREFIX).trim()
                if (parentId.isEmpty()) {
                    return DebugProviderResponses.error(
                        DebugProviderResponses.HTTP_BAD_REQUEST,
                        AutomationErrorCodes.BAD_REQUEST,
                        "Parent identifier must not be empty",
                    )
                }
                val readCheck = SelfElevationGuard.checkReadTarget(parentId)
                if (!readCheck.allowed) {
                    return DebugProviderResponses.error(
                        DebugProviderResponses.HTTP_FORBIDDEN,
                        readCheck.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                        readCheck.reason ?: "Target read is forbidden",
                    )
                }
                val response = engine.listChildren(parentId, queryParams)
                if (response.ok) {
                    DebugProviderResponses.ok(AutomationJson.encodeToString(response))
                } else {
                    DispatchResult(
                        ok = false,
                        statusCode = DebugProviderResponses.HTTP_NOT_IMPLEMENTED,
                        json = AutomationJson.encodeToString(response),
                        errorCode = UiNavErrorCodes.BRIDGE_UNAVAILABLE,
                    )
                }
            }
            else -> DebugProviderResponses.error(
                DebugProviderResponses.HTTP_NOT_FOUND,
                AutomationErrorCodes.NOT_FOUND,
                "Unknown navigation endpoint: $path",
            )
        }
    }

    suspend fun handleCall(
        normalizedMethod: String,
        arg: String?,
        extras: Map<String, String>,
    ): DispatchResult {
        val scopeError = checkScope(AdbAutomationScope.UI_READ_NAV)
        if (scopeError != null) return scopeError

        return when (normalizedMethod) {
            METHOD_PLAN -> handlePlan(arg, extras)
            METHOD_GOTO -> handleGoto(arg, extras)
            METHOD_WAIT -> handleWait(arg, extras)
            METHOD_ASSERT -> handleAssert(arg, extras)
            else -> DebugProviderResponses.error(
                DebugProviderResponses.HTTP_NOT_IMPLEMENTED,
                AutomationErrorCodes.NOT_IMPLEMENTED,
                "Unsupported navigation method: $normalizedMethod",
            )
        }
    }

    suspend fun handleAct(
        target: String?,
        action: String,
        extras: Map<String, String>,
    ): DispatchResult {
        val scopeError = checkScope(AdbAutomationScope.UI_ACT)
        if (scopeError != null) return scopeError
        val targetId = resolveTargetId(target, extras)
            ?: return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_BAD_REQUEST,
                AutomationErrorCodes.BAD_REQUEST,
                "Navigation 'act' requires a target identifier; pass --arg <targetId> (for example: --method act --arg <targetId>)",
            )
        val effectiveAction = action.trim().ifEmpty { DebugProviderDispatcher.DEFAULT_ACT_ACTION }
        val mergedExtras = if ("action" in extras) extras else extras + ("action" to effectiveAction)
        val result = engine.act(targetId, mergedExtras)
        return toDispatchResult(result)
    }

    private fun handlePlan(arg: String?, extras: Map<String, String>): DispatchResult {
        val targetId = resolveTargetId(arg, extras)
            ?: return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_BAD_REQUEST,
                AutomationErrorCodes.BAD_REQUEST,
                "Navigation 'plan' requires a target identifier",
            )
        val readCheck = SelfElevationGuard.checkReadTarget(targetId)
        if (!readCheck.allowed) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_FORBIDDEN,
                readCheck.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                readCheck.reason ?: "Target read is forbidden",
            )
        }
        val response = engine.plan(targetId, extras)
        return DispatchResult(
            ok = response.ok,
            statusCode = if (response.ok) DebugProviderResponses.HTTP_OK else mapErrorStatus(response.blockerCode),
            json = AutomationJson.encodeToString(response),
            errorCode = response.blockerCode,
        )
    }

    private suspend fun handleGoto(arg: String?, extras: Map<String, String>): DispatchResult {
        val targetId = resolveTargetId(arg, extras)
            ?: return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_BAD_REQUEST,
                AutomationErrorCodes.BAD_REQUEST,
                "Navigation 'goto' requires a target identifier",
            )
        val result = engine.goto(targetId, extras)
        return toDispatchResult(result)
    }

    private suspend fun handleWait(arg: String?, extras: Map<String, String>): DispatchResult {
        val targetId = resolveTargetId(arg, extras)
        if (targetId != null) {
            val readCheck = SelfElevationGuard.checkReadTarget(targetId)
            if (!readCheck.allowed) {
                return DebugProviderResponses.error(
                    DebugProviderResponses.HTTP_FORBIDDEN,
                    readCheck.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                    readCheck.reason ?: "Target read is forbidden",
                )
            }
        }
        val response = engine.waitFor(targetId, extras)
        return DispatchResult(
            ok = response.ok,
            statusCode = if (response.ok) DebugProviderResponses.HTTP_OK else mapErrorStatus(response.errorCode),
            json = AutomationJson.encodeToString(response),
            errorCode = response.errorCode,
        )
    }

    private suspend fun handleAssert(arg: String?, extras: Map<String, String>): DispatchResult {
        val targetId = resolveTargetId(arg, extras)
            ?: return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_BAD_REQUEST,
                AutomationErrorCodes.BAD_REQUEST,
                "Navigation 'assert' requires a target identifier",
            )
        val readCheck = SelfElevationGuard.checkReadTarget(targetId)
        if (!readCheck.allowed) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_FORBIDDEN,
                readCheck.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                readCheck.reason ?: "Target read is forbidden",
            )
        }
        val response = engine.assertTarget(targetId, extras)
        return DispatchResult(
            ok = response.ok,
            statusCode = if (response.ok) DebugProviderResponses.HTTP_OK else DebugProviderResponses.HTTP_BAD_REQUEST,
            json = AutomationJson.encodeToString(response),
            errorCode = if (response.ok) null else UiNavErrorCodes.ASSERTION_FAILED,
        )
    }

    private fun checkAnyActiveScope(): DispatchResult? {
        val session = sessionManager.currentSnapshot()
        if (!session.isActive) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_FORBIDDEN,
                AutomationErrorCodes.SESSION_INACTIVE,
                "ADB automation session is inactive or expired",
            )
        }
        if (session.grantedScopes.isEmpty()) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_FORBIDDEN,
                AutomationErrorCodes.SCOPE_DENIED,
                "Active session has no granted scopes",
            )
        }
        return null
    }

    private fun checkScope(required: AdbAutomationScope): DispatchResult? {
        val session = sessionManager.currentSnapshot()
        if (!session.isActive) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_FORBIDDEN,
                AutomationErrorCodes.SESSION_INACTIVE,
                "ADB automation session is inactive or expired",
            )
        }
        if (required !in session.grantedScopes) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_FORBIDDEN,
                AutomationErrorCodes.SCOPE_DENIED,
                "Missing required scope: ${required.wireName}",
            )
        }
        return null
    }

    private fun resolveTargetId(arg: String?, extras: Map<String, String>): String? =
        arg?.trim()?.takeIf { it.isNotEmpty() }
            ?: extras[PARAM_TARGET]?.trim()?.takeIf { it.isNotEmpty() }
            ?: extras[PARAM_TARGET_ID]?.trim()?.takeIf { it.isNotEmpty() }

    private fun toDispatchResult(result: UiNavigationResult): DispatchResult = DispatchResult(
        ok = result.ok,
        statusCode = if (result.ok) DebugProviderResponses.HTTP_OK else mapErrorStatus(result.errorCode),
        json = AutomationJson.encodeToString(result),
        errorCode = result.errorCode,
    )

    private fun mapErrorStatus(errorCode: String?): Int = when (errorCode) {
        AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
        AutomationErrorCodes.SESSION_INACTIVE,
        AutomationErrorCodes.SCOPE_DENIED,
        UiNavErrorCodes.REQUIRES_LOGIN,
        -> DebugProviderResponses.HTTP_FORBIDDEN
        UiNavErrorCodes.TARGET_NOT_FOUND -> DebugProviderResponses.HTTP_NOT_FOUND
        UiNavErrorCodes.BUSY,
        UiNavErrorCodes.STALE_TARGET,
        UiNavErrorCodes.AMBIGUOUS_TARGET,
        UiNavErrorCodes.BLOCKED_BY_DIALOG,
        AutomationErrorCodes.REQUEST_CONFLICT,
        AutomationErrorCodes.LIFECYCLE_INTERRUPTED,
        -> DebugProviderResponses.HTTP_CONFLICT
        AutomationErrorCodes.REGISTRY_FULL -> DebugProviderResponses.HTTP_TOO_MANY_REQUESTS
        UiNavErrorCodes.BRIDGE_UNAVAILABLE -> DebugProviderResponses.HTTP_NOT_IMPLEMENTED
        AutomationErrorCodes.EXECUTION_FAILED -> DebugProviderResponses.HTTP_INTERNAL_ERROR
        else -> DebugProviderResponses.HTTP_BAD_REQUEST
    }

    companion object {
        const val PATH_TARGETS: String = "/v1/targets"
        const val PATH_TARGETS_PREFIX: String = "/v1/targets/"
        const val PATH_VISIBLE: String = "/v1/visible"
        const val PATH_CHILDREN_PREFIX: String = "/v1/children/"
        const val PATH_ACTIONS: String = "/v1/actions"
        const val PATH_TOOLS: String = "/v1/tools"

        const val METHOD_PLAN: String = "plan"
        const val METHOD_GOTO: String = "goto"
        const val METHOD_WAIT: String = "wait"
        const val METHOD_ASSERT: String = "assert"

        private const val PARAM_QUERY: String = "q"
        private const val PARAM_CURSOR: String = "cursor"
        private const val PARAM_LIMIT: String = "limit"
        private const val PARAM_TARGET: String = "target"
        private const val PARAM_TARGET_ID: String = "targetId"

        private val NAVIGATION_CALL_METHODS: Set<String> = setOf(
            METHOD_PLAN, METHOD_GOTO, METHOD_WAIT, METHOD_ASSERT,
        )
    }
}
