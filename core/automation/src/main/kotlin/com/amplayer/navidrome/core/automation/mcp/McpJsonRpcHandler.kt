package com.amplayer.navidrome.core.automation.mcp

import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorResponse
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.registry.AutomationToolDescriptor
import com.amplayer.navidrome.core.automation.registry.ToolRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.SelfElevationGuard
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateProvider
import com.amplayer.navidrome.core.automation.spi.EmptyAutomationHostStateProvider
import com.amplayer.navidrome.core.automation.transport.DebugProviderResponses
import com.amplayer.navidrome.core.automation.transport.DebugToolInvokeHandler
import java.nio.charset.StandardCharsets
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Implements the MCP Streamable HTTP JSON-RPC 2.0 protocol (`initialize`, `notifications/initialized`,
 * `tools/list`, `tools/call`), dynamically exposing scope-filtered tools from [ToolRegistry] and
 * read/navigation primitives from [UiAutomationEngine] under shared session and guard policies.
 */
@Singleton
class McpJsonRpcHandler private constructor(
    private val sessionManager: AdbAutomationSessionManager,
    private val lifecycleGuard: AutomationLifecycleGuard,
    private val requestRegistry: AutomationRequestRegistry,
    private val toolRegistry: ToolRegistry,
    private val toolInvokeHandler: DebugToolInvokeHandler,
    private val uiAutomationEngine: UiAutomationEngine,
    private val hostStateProvider: AutomationHostStateProvider,
) {
    @Inject
    constructor(
        sessionManager: AdbAutomationSessionManager,
        lifecycleGuard: AutomationLifecycleGuard,
        requestRegistry: AutomationRequestRegistry,
        toolRegistry: ToolRegistry,
        toolInvokeHandler: DebugToolInvokeHandler,
        uiAutomationEngine: UiAutomationEngine,
        optionalHostStateProvider: Optional<AutomationHostStateProvider>,
    ) : this(
        sessionManager = sessionManager,
        lifecycleGuard = lifecycleGuard,
        requestRegistry = requestRegistry,
        toolRegistry = toolRegistry,
        toolInvokeHandler = toolInvokeHandler,
        uiAutomationEngine = uiAutomationEngine,
        hostStateProvider = optionalHostStateProvider.orElse(EmptyAutomationHostStateProvider),
    )

    internal suspend fun handleRequest(bodyBytes: ByteArray): McpHttpResponse {
        val rawBody = String(bodyBytes, StandardCharsets.UTF_8).trim()
        if (rawBody.isEmpty()) {
            return jsonRpcErrorResponse(id = JsonNull, code = JSON_RPC_PARSE_ERROR, message = "Empty JSON-RPC body")
        }
        val element = try {
            AutomationJson.parseToJsonElement(rawBody)
        } catch (_: SerializationException) {
            return jsonRpcErrorResponse(id = JsonNull, code = JSON_RPC_PARSE_ERROR, message = "Malformed JSON payload")
        } catch (_: IllegalArgumentException) {
            return jsonRpcErrorResponse(id = JsonNull, code = JSON_RPC_PARSE_ERROR, message = "Malformed JSON payload")
        }
        val root = element as? JsonObject
            ?: return jsonRpcErrorResponse(id = JsonNull, code = JSON_RPC_PARSE_ERROR, message = "Expected JSON-RPC object")

        val id = root["id"]
        val jsonRpcVersion = (root["jsonrpc"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val method = (root["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        if (jsonRpcVersion != JSON_RPC_VERSION || method.isNullOrEmpty()) {
            return jsonRpcErrorResponse(id ?: JsonNull, JSON_RPC_INVALID_REQUEST, "Invalid JSON-RPC 2.0 request envelope")
        }

        return when (method) {
            METHOD_NOTIFICATIONS_INITIALIZED, METHOD_NOTIFICATIONS_CANCELLED ->
                McpHttpResponse(statusCode = 202, reasonPhrase = "Accepted", body = ByteArray(0), contentType = null)
            METHOD_INITIALIZE -> handleInitialize(id ?: JsonNull)
            METHOD_PING -> jsonRpcResultResponse(id ?: JsonNull, buildJsonObject {})
            METHOD_TOOLS_LIST -> handleToolsList(id ?: JsonNull)
            METHOD_TOOLS_CALL -> handleToolsCall(id ?: JsonNull, root["params"])
            else -> jsonRpcErrorResponse(id ?: JsonNull, JSON_RPC_METHOD_NOT_FOUND, "Unknown JSON-RPC method '$method'")
        }
    }

    private fun handleInitialize(id: JsonElement): McpHttpResponse {
        val result = buildJsonObject {
            put("protocolVersion", MCP_PROTOCOL_VERSION)
            put("capabilities", buildJsonObject { put("tools", buildJsonObject {}) })
            put("serverInfo", buildJsonObject { put("name", SERVER_NAME); put("version", SERVER_VERSION) })
        }
        return jsonRpcResultResponse(id, result)
    }

    private fun handleToolsList(id: JsonElement): McpHttpResponse {
        val session = sessionManager.currentSnapshot()
        if (!isMcpSessionActive(session)) {
            return jsonRpcResultResponse(id, buildJsonObject { put("tools", buildJsonArray {}) })
        }
        val registryDescriptors = toolRegistry.listTools().filter { descriptor ->
            isDescriptorPermitted(descriptor, session.grantedScopes)
        }
        val registryIds = registryDescriptors.mapTo(HashSet()) { it.id }

        val toolsJson = buildJsonArray {
            if (AdbAutomationScope.UI_READ_NAV in session.grantedScopes) {
                for (builtIn in BUILTIN_READ_NAV_DESCRIPTORS) {
                    if (builtIn.id !in registryIds) {
                        add(descriptorToMcpToolJson(builtIn, includeRequestId = false))
                    }
                }
            }
            for (descriptor in registryDescriptors) {
                add(descriptorToMcpToolJson(descriptor, includeRequestId = true))
            }
        }
        return jsonRpcResultResponse(id, buildJsonObject { put("tools", toolsJson) })
    }

    private suspend fun handleToolsCall(id: JsonElement, rawParams: JsonElement?): McpHttpResponse {
        val params = rawParams as? JsonObject
            ?: return jsonRpcErrorResponse(id, JSON_RPC_INVALID_PARAMS, "Expected JSON object for 'params'")
        val toolName = (params["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
        if (toolName.isEmpty()) {
            return jsonRpcErrorResponse(id, JSON_RPC_INVALID_PARAMS, "Missing non-empty tool 'name' in params")
        }
        val arguments = when (val rawArguments = params["arguments"]) {
            null, is JsonNull -> emptyMap()
            is JsonObject -> flattenArguments(rawArguments)
            else -> return jsonRpcErrorResponse(id, JSON_RPC_INVALID_PARAMS, "Tool 'arguments' must be a JSON object")
        }

        val elevationCheck = SelfElevationGuard.checkAction(action = toolName, target = toolName, arguments = arguments)
        if (!elevationCheck.allowed) {
            val payload = encodeAutomationError(
                elevationCheck.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                elevationCheck.reason ?: "Tool call violates self-elevation boundary",
            )
            return mcpToolContentResponse(id, payload, isError = true)
        }

        val session = sessionManager.currentSnapshot()
        if (!isMcpSessionActive(session)) {
            val payload = encodeAutomationError(
                AutomationErrorCodes.SESSION_INACTIVE,
                "ADB automation session or MCP loopback bridge is inactive",
            )
            return mcpToolContentResponse(id, payload, isError = true)
        }

        if (toolName in BUILTIN_READ_NAV_TOOL_NAMES && toolRegistry.findTool(toolName) == null) {
            return dispatchBuiltInReadNavTool(id, session, toolName, arguments)
        }

        val dispatchResult = toolInvokeHandler.handleInvoke(session = session, arg = toolName, extras = arguments)
        return mcpToolContentResponse(id, dispatchResult.json, isError = !dispatchResult.ok)
    }

    private suspend fun dispatchBuiltInReadNavTool(
        id: JsonElement,
        session: AdbSessionSnapshot,
        toolName: String,
        arguments: Map<String, String>,
    ): McpHttpResponse {
        if (AdbAutomationScope.UI_READ_NAV !in session.grantedScopes) {
            val payload = encodeAutomationError(
                errorCode = AutomationErrorCodes.SCOPE_DENIED,
                message = "Missing required scope: ${AdbAutomationScope.UI_READ_NAV.wireName}",
            )
            return mcpToolContentResponse(id = id, payloadJson = payload, isError = true)
        }
        return when (toolName) {
            TOOL_GET_STATE -> {
                val target = arguments["target"]?.trim()?.takeIf { it.isNotEmpty() }
                if (target != null) {
                    val readCheck = SelfElevationGuard.checkReadTarget(target)
                    if (!readCheck.allowed) {
                        val payload = encodeAutomationError(
                            errorCode = readCheck.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                            message = readCheck.reason ?: "Target read is forbidden",
                        )
                        return mcpToolContentResponse(id = id, payloadJson = payload, isError = true)
                    }
                }
                val stateResult = DebugProviderResponses.state(
                    session = session,
                    lifecycle = lifecycleGuard.state.value,
                    host = hostStateProvider.currentHostState(),
                    activeRequestCount = requestRegistry.activeCount(),
                )
                mcpToolContentResponse(id = id, payloadJson = stateResult.json, isError = !stateResult.ok)
            }
            TOOL_LIST_TARGETS -> {
                val response = uiAutomationEngine.listTargets(
                    query = arguments["q"] ?: arguments["query"],
                    cursor = arguments["cursor"],
                    limit = arguments["limit"]?.toIntOrNull(),
                )
                mcpToolContentResponse(id = id, payloadJson = AutomationJson.encodeToString(response), isError = false)
            }
            TOOL_PLAN_NAVIGATION -> {
                val targetId = resolveTargetId(arguments)
                    ?: return jsonRpcErrorResponse(id, JSON_RPC_INVALID_PARAMS, "Missing required 'targetId'")
                val readCheck = SelfElevationGuard.checkReadTarget(targetId)
                if (!readCheck.allowed) {
                    val payload = encodeAutomationError(
                        errorCode = readCheck.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                        message = readCheck.reason ?: "Target read is forbidden",
                    )
                    return mcpToolContentResponse(id = id, payloadJson = payload, isError = true)
                }
                val plan = uiAutomationEngine.plan(targetId, arguments)
                mcpToolContentResponse(id = id, payloadJson = AutomationJson.encodeToString(plan), isError = !plan.ok)
            }
            TOOL_GOTO_TARGET -> {
                val targetId = resolveTargetId(arguments)
                    ?: return jsonRpcErrorResponse(id, JSON_RPC_INVALID_PARAMS, "Missing required 'targetId'")
                val navResult = uiAutomationEngine.goto(targetId, arguments)
                mcpToolContentResponse(
                    id = id,
                    payloadJson = AutomationJson.encodeToString(navResult),
                    isError = !navResult.ok,
                )
            }
            else -> mcpToolContentResponse(
                id = id,
                payloadJson = encodeAutomationError(AutomationErrorCodes.NOT_FOUND, "Unknown tool '$toolName'"),
                isError = true,
            )
        }
    }

    private fun isMcpSessionActive(session: AdbSessionSnapshot): Boolean =
        session.isActive && AdbAutomationScope.MCP_LOOPBACK in session.grantedScopes

    private fun isDescriptorPermitted(
        descriptor: AutomationToolDescriptor,
        grantedScopes: Set<AdbAutomationScope>,
    ): Boolean {
        if (!SelfElevationGuard.checkAction(action = descriptor.id, target = descriptor.id).allowed) {
            return false
        }
        val required = descriptor.requiredScopes.map { raw ->
            AdbAutomationScope.fromWireName(raw) ?: return false
        }
        return grantedScopes.containsAll(required)
    }

    private fun descriptorToMcpToolJson(
        descriptor: AutomationToolDescriptor,
        includeRequestId: Boolean,
    ): JsonObject {
        val requiredFields = mutableListOf<String>()
        val properties = buildJsonObject {
            if (includeRequestId && descriptor.parametersSchema.none { it.name == "requestId" }) {
                put(
                    "requestId",
                    buildJsonObject {
                        put("type", "string")
                        put("description", "Optional caller requestId for idempotency and audit tracking")
                    },
                )
            }
            for (param in descriptor.parametersSchema) {
                put(param.name, paramSpecToJsonSchema(param))
                if (param.required) requiredFields += param.name
            }
        }
        val inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", properties)
            if (requiredFields.isNotEmpty()) {
                put("required", buildJsonArray { requiredFields.forEach { add(JsonPrimitive(it)) } })
            }
        }
        return buildJsonObject {
            put("name", descriptor.id)
            put("description", descriptor.description)
            put("inputSchema", inputSchema)
        }
    }

    private fun paramSpecToJsonSchema(param: UiTargetParamSpec): JsonObject = buildJsonObject {
        when (param.type.trim().lowercase()) {
            "int", "integer" -> put("type", "integer")
            "number", "float", "double" -> put("type", "number")
            "bool", "boolean" -> put("type", "boolean")
            "string_list" -> {
                put("type", "array")
                put("items", buildJsonObject { put("type", "string") })
            }
            else -> put("type", "string")
        }
        if (param.description.isNotBlank()) put("description", param.description)
        if (param.allowedValues.isNotEmpty()) {
            put("enum", buildJsonArray { param.allowedValues.forEach { add(JsonPrimitive(it)) } })
        }
        param.min?.let { put("minimum", it) }
        param.max?.let { put("maximum", it) }
    }

    private fun flattenArguments(obj: JsonObject): Map<String, String> = buildMap(obj.size) {
        for ((key, value) in obj) {
            when (value) {
                is JsonNull -> Unit
                is JsonPrimitive -> put(key, value.content)
                is JsonArray, is JsonObject -> put(key, value.toString())
            }
        }
    }

    private fun resolveTargetId(arguments: Map<String, String>): String? =
        arguments["targetId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: arguments["target"]?.trim()?.takeIf { it.isNotEmpty() }

    private fun mcpToolContentResponse(id: JsonElement, payloadJson: String, isError: Boolean): McpHttpResponse {
        val result = buildJsonObject {
            put("content", buildJsonArray { add(buildJsonObject { put("type", "text"); put("text", payloadJson) }) })
            put("isError", isError)
        }
        return jsonRpcResultResponse(id, result)
    }

    private fun jsonRpcResultResponse(id: JsonElement, result: JsonElement): McpHttpResponse {
        val envelope = buildJsonObject { put("jsonrpc", JSON_RPC_VERSION); put("id", id); put("result", result) }
        return McpHttpResponse(200, "OK", envelope.toString().toByteArray(StandardCharsets.UTF_8))
    }

    private fun jsonRpcErrorResponse(id: JsonElement, code: Int, message: String): McpHttpResponse {
        val envelope = buildJsonObject {
            put("jsonrpc", JSON_RPC_VERSION)
            put("id", id)
            put("error", buildJsonObject { put("code", code); put("message", message) })
        }
        return McpHttpResponse(200, "OK", envelope.toString().toByteArray(StandardCharsets.UTF_8))
    }

    private fun encodeAutomationError(errorCode: String, message: String): String =
        AutomationJson.encodeToString(AutomationErrorResponse(errorCode = errorCode, message = message))

    companion object {
        const val JSON_RPC_VERSION: String = "2.0"
        const val MCP_PROTOCOL_VERSION: String = "2025-03-26"
        const val SERVER_NAME: String = "WeiloX"
        const val SERVER_VERSION: String = "1"

        const val JSON_RPC_PARSE_ERROR: Int = -32700
        const val JSON_RPC_INVALID_REQUEST: Int = -32600
        const val JSON_RPC_METHOD_NOT_FOUND: Int = -32601
        const val JSON_RPC_INVALID_PARAMS: Int = -32602

        const val METHOD_INITIALIZE: String = "initialize"
        const val METHOD_NOTIFICATIONS_INITIALIZED: String = "notifications/initialized"
        const val METHOD_NOTIFICATIONS_CANCELLED: String = "notifications/cancelled"
        const val METHOD_PING: String = "ping"
        const val METHOD_TOOLS_LIST: String = "tools/list"
        const val METHOD_TOOLS_CALL: String = "tools/call"

        const val TOOL_GET_STATE: String = "get_state"
        const val TOOL_LIST_TARGETS: String = "list_targets"
        const val TOOL_PLAN_NAVIGATION: String = "plan_navigation"
        const val TOOL_GOTO_TARGET: String = "goto_target"

        private val BUILTIN_READ_NAV_TOOL_NAMES: Set<String> = setOf(
            TOOL_GET_STATE,
            TOOL_LIST_TARGETS,
            TOOL_PLAN_NAVIGATION,
            TOOL_GOTO_TARGET,
        )

        private val BUILTIN_READ_NAV_DESCRIPTORS: List<AutomationToolDescriptor> = listOf(
            AutomationToolDescriptor(
                id = TOOL_GET_STATE,
                description = "Read current WeiloX automation session, lifecycle, route, and playback state",
                parametersSchema = listOf(
                    UiTargetParamSpec(name = "target", type = "string", required = false, description = "Optional target to inspect"),
                ),
                requiredScopes = listOf(AdbAutomationScope.UI_READ_NAV.wireName),
            ),
            AutomationToolDescriptor(
                id = TOOL_LIST_TARGETS,
                description = "List discoverable canonical UI targets with live availability metadata",
                parametersSchema = listOf(
                    UiTargetParamSpec(name = "q", type = "string", required = false, description = "Optional filter query"),
                    UiTargetParamSpec(name = "cursor", type = "string", required = false, description = "Pagination cursor"),
                    UiTargetParamSpec(name = "limit", type = "int", required = false, description = "Maximum items per page"),
                ),
                requiredScopes = listOf(AdbAutomationScope.UI_READ_NAV.wireName),
            ),
            AutomationToolDescriptor(
                id = TOOL_PLAN_NAVIGATION,
                description = "Compute the deterministic read-only navigation plan to a canonical UI target",
                parametersSchema = listOf(
                    UiTargetParamSpec(name = "targetId", type = "string", required = true, description = "Canonical UI target identifier"),
                ),
                requiredScopes = listOf(AdbAutomationScope.UI_READ_NAV.wireName),
            ),
            AutomationToolDescriptor(
                id = TOOL_GOTO_TARGET,
                description = "Execute read-only normal-path navigation to a canonical UI target and wait for settle",
                parametersSchema = listOf(
                    UiTargetParamSpec(name = "targetId", type = "string", required = true, description = "Canonical UI target identifier"),
                    UiTargetParamSpec(name = "align", type = "string", required = false, description = "Optional viewport alignment"),
                ),
                requiredScopes = listOf(AdbAutomationScope.UI_READ_NAV.wireName),
            ),
        )

        fun createForTesting(
            sessionManager: AdbAutomationSessionManager,
            lifecycleGuard: AutomationLifecycleGuard,
            requestRegistry: AutomationRequestRegistry,
            toolRegistry: ToolRegistry,
            toolInvokeHandler: DebugToolInvokeHandler,
            uiAutomationEngine: UiAutomationEngine,
            hostStateProvider: AutomationHostStateProvider = EmptyAutomationHostStateProvider,
        ): McpJsonRpcHandler = McpJsonRpcHandler(
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            requestRegistry = requestRegistry,
            toolRegistry = toolRegistry,
            toolInvokeHandler = toolInvokeHandler,
            uiAutomationEngine = uiAutomationEngine,
            hostStateProvider = hostStateProvider,
        )
    }
}
