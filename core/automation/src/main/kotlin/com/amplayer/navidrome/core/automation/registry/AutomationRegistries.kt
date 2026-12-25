package com.amplayer.navidrome.core.automation.registry

import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiTargetCatalogExtendedTargets
import com.amplayer.navidrome.core.automation.navigation.UiTargetCatalogSpec
import com.amplayer.navidrome.core.automation.navigation.UiTargetDescriptor
import com.amplayer.navidrome.core.automation.navigation.UiTargetPage
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorResponse
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.SelfElevationGuard
import com.amplayer.navidrome.core.automation.spi.AutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.encodeToString

/**
 * Merges built-in [UiTargetCatalogSpec] targets with all multibound [TargetCatalogContributor]s,
 * deduplicating by target ID so contributors can extend or refine metadata cleanly.
 */
@Singleton
class TargetRegistry @Inject constructor(
    contributors: Set<@JvmSuppressWildcards TargetCatalogContributor>,
) {
    private val mergedById: Map<String, UiTargetDescriptor> = buildMap {
        UiTargetCatalogSpec.ALL_TARGETS.forEach { put(it.id, it) }
        contributors.sortedBy { it.contributorId }.forEach { contributor ->
            contributor.targets().forEach { descriptor ->
                if (descriptor.id.isNotBlank()) put(descriptor.id.trim(), descriptor)
            }
        }
    }

    private val mergedList: List<UiTargetDescriptor> = mergedById.values.toList()

    fun isKnownTarget(targetId: String): Boolean = targetId.trim() in mergedById

    fun findTarget(
        targetId: String,
        snapshot: UiHostSnapshot? = null,
    ): UiTargetDescriptor? {
        val base = mergedById[targetId.trim()] ?: return null
        return if (snapshot == null) base else enrich(base, snapshot)
    }

    fun queryTargets(
        query: String? = null,
        cursor: String? = null,
        pageSize: Int = UiTargetCatalogSpec.DEFAULT_PAGE_SIZE,
        snapshot: UiHostSnapshot? = null,
    ): UiTargetPage {
        val normalizedQuery = query?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val filtered = if (normalizedQuery.isEmpty()) {
            mergedList
        } else {
            mergedList.filter { descriptor ->
                descriptor.id.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                    descriptor.category.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                    descriptor.type.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                    descriptor.description.lowercase(Locale.ROOT).contains(normalizedQuery)
            }
        }
        val offset = cursor?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val limit = pageSize.coerceIn(1, UiTargetCatalogSpec.MAX_PAGE_SIZE)
        val slice = if (offset >= filtered.size) {
            emptyList()
        } else {
            filtered.subList(offset, minOf(offset + limit, filtered.size))
        }
        val nextOffset = offset + slice.size
        val nextCursor = if (nextOffset < filtered.size) nextOffset.toString() else null
        val enriched = if (snapshot == null) slice else slice.map { enrich(it, snapshot) }
        return UiTargetPage(totalCount = filtered.size, nextCursor = nextCursor, targets = enriched)
    }

    private fun enrich(descriptor: UiTargetDescriptor, snapshot: UiHostSnapshot): UiTargetDescriptor {
        val blocker = UiTargetCatalogSpec.evaluateAvailability(descriptor, snapshot)
        return if (blocker == null) {
            descriptor.copy(reachable = true, unavailableReason = null, unreachableReason = null)
        } else {
            descriptor.copy(
                reachable = false,
                unavailableReason = blocker.first,
                unreachableReason = UiTargetCatalogExtendedTargets.resolveUnreachableReason(descriptor, snapshot, blocker.first),
                requiresLogin = descriptor.requiresLogin || blocker.first == UiNavErrorCodes.REQUIRES_LOGIN,
            )
        }
    }

    companion object {
        val Empty: TargetRegistry = TargetRegistry(emptySet())

        fun createForTesting(contributors: Set<TargetCatalogContributor> = emptySet()): TargetRegistry =
            TargetRegistry(contributors)
    }
}

/**
 * Exposes built-in [AutomationTargetType] default action sets and custom multibound
 * [AutomationActionAdapter]s for `/v1/actions` discovery and dispatch.
 */
@Singleton
class ActionRegistry @Inject constructor(
    adapters: Set<@JvmSuppressWildcards AutomationActionAdapter>,
) {
    private val orderedAdapters: List<AutomationActionAdapter> = adapters.sortedBy { it.adapterId }

    fun defaultActionsFor(type: AutomationTargetType): List<String> = type.defaultActions

    fun defaultActionsByType(): Map<String, List<String>> =
        AutomationTargetType.entries.associate { it.wireName to it.defaultActions }

    fun listAdapters(): List<AutomationActionAdapter> = orderedAdapters

    fun findAdapter(
        targetId: String,
        targetType: AutomationTargetType,
        action: String,
    ): AutomationActionAdapter? = orderedAdapters.firstOrNull { it.supports(targetId, targetType, action) }

    fun isActionSupported(
        targetId: String,
        targetType: AutomationTargetType,
        action: String,
    ): Boolean {
        val normalized = action.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return false
        return normalized in BUILT_IN_ACTIONS || findAdapter(targetId, targetType, normalized) != null
    }

    fun toCatalogResponse(): ActionsCatalogResponse = ActionsCatalogResponse(
        targetTypeDefaults = defaultActionsByType(),
        customAdapters = orderedAdapters.map { adapter ->
            val d = adapter.descriptor
            ActionAdapterSummaryDto(
                adapterId = adapter.adapterId,
                action = d.action,
                description = d.description,
                targetTypes = d.targetTypes,
                params = d.params,
            )
        },
    )

    companion object {
        val BUILT_IN_ACTIONS: Set<String> =
            AutomationTargetType.entries.flatMapTo(LinkedHashSet()) { it.defaultActions } + UiNavActions.ALL

        val Empty: ActionRegistry = ActionRegistry(emptySet())

        fun createForTesting(adapters: Set<AutomationActionAdapter> = emptySet()): ActionRegistry =
            ActionRegistry(adapters)
    }
}

/**
 * Validation result produced when resolving a dynamic [NavigationNodeEdge] chain.
 */
internal data class DynamicNavigationChain(
    val anchorParentId: String,
    val edges: List<NavigationNodeEdge>,
    val missingParams: List<String> = emptyList(),
    val blockerCode: String? = null,
    val blockerReason: String? = null,
)

/**
 * Collects multibound [NavigationNodeContributor] edges and resolves parent-chain path segments
 * back to any currently active ancestor or built-in target in [UiTargetCatalogSpec].
 */
@Singleton
class NavigationRegistry @Inject constructor(
    contributors: Set<@JvmSuppressWildcards NavigationNodeContributor>,
    stepHandlers: Set<@JvmSuppressWildcards NavigationStepHandler>,
) {
    constructor(
        contributors: Set<NavigationNodeContributor>,
    ) : this(contributors, emptySet())

    private val edgesByNodeId: Map<String, NavigationNodeEdge> = buildMap {
        contributors.sortedBy { it.contributorId }.forEach { contributor ->
            contributor.edges().forEach { edge ->
                if (edge.nodeId.isNotBlank() && edge.parentId.isNotBlank()) {
                    put(edge.nodeId.trim(), edge)
                }
            }
        }
    }

    private val orderedStepHandlers: List<NavigationStepHandler> = stepHandlers.sortedBy { it.handlerId }

    fun findEdge(nodeId: String): NavigationNodeEdge? = edgesByNodeId[nodeId.trim()]

    fun hasEdge(nodeId: String): Boolean = nodeId.trim() in edgesByNodeId

    fun listStepHandlers(): List<NavigationStepHandler> = orderedStepHandlers

    fun findStepHandler(step: UiNavStepSpec): NavigationStepHandler? =
        orderedStepHandlers.firstOrNull { it.supports(step) }

    internal fun resolveChain(
        targetId: String,
        snapshot: UiHostSnapshot,
        args: Map<String, String>,
        stopAtAncestors: Set<String> = emptySet(),
    ): DynamicNavigationChain? {
        val normalized = targetId.trim()
        if (normalized !in edgesByNodeId) return null

        val reversed = mutableListOf<NavigationNodeEdge>()
        val visited = LinkedHashSet<String>()
        var cursor = normalized
        while (cursor in edgesByNodeId && visited.size < MAX_CHAIN_DEPTH) {
            if (!visited.add(cursor)) return null
            val edge = edgesByNodeId[cursor] ?: break
            reversed += edge
            cursor = edge.parentId.trim()
            if (cursor in stopAtAncestors || UiTargetCatalogSpec.isKnownTarget(cursor)) {
                break
            }
        }
        if (reversed.isEmpty()) return null
        if (cursor !in stopAtAncestors && !UiTargetCatalogSpec.isKnownTarget(cursor)) {
            return null
        }

        val chain = reversed.asReversed()
        val missingParams = mutableListOf<String>()
        for (edge in chain) {
            if (edge.requiredSourceKinds.isNotEmpty() && snapshot.activeSourceKind !in edge.requiredSourceKinds) {
                return DynamicNavigationChain(
                    anchorParentId = cursor,
                    edges = emptyList(),
                    blockerCode = UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE,
                    blockerReason = "Target '${edge.nodeId}' is unavailable for active source ${snapshot.activeSourceKind}",
                )
            }
            if (edge.requiresLogin && !snapshot.isLoggedIn) {
                return DynamicNavigationChain(
                    anchorParentId = cursor,
                    edges = emptyList(),
                    blockerCode = UiNavErrorCodes.REQUIRES_LOGIN,
                    blockerReason = "Target '${edge.nodeId}' requires an authenticated source session",
                )
            }
            for (param in edge.requiredParams) {
                if (args[param].isNullOrBlank() && param !in missingParams) {
                    missingParams += param
                }
            }
        }

        return DynamicNavigationChain(
            anchorParentId = cursor,
            edges = chain,
            missingParams = missingParams,
        )
    }

    companion object {
        private const val MAX_CHAIN_DEPTH: Int = 16
        val Empty: NavigationRegistry = NavigationRegistry(emptySet(), emptySet())

        fun createForTesting(
            contributors: Set<NavigationNodeContributor> = emptySet(),
            stepHandlers: Set<NavigationStepHandler> = emptySet(),
        ): NavigationRegistry = NavigationRegistry(contributors, stepHandlers)
    }
}

/**
 * Collects multibound [AutomationToolContributor]s and dynamic host-audited plugin tools,
 * enforcing [SelfElevationGuard] and required scopes before execution.
 */
@Singleton
class ToolRegistry @Inject constructor(
    staticContributors: Set<@JvmSuppressWildcards AutomationToolContributor>,
) {
    private val staticById: Map<String, AutomationToolContributor> = buildMap {
        staticContributors.sortedBy { it.descriptor.id }.forEach { contributor ->
            val id = contributor.descriptor.id.trim()
            if (id.isNotEmpty()) put(id, contributor)
        }
    }

    private val dynamicById = ConcurrentHashMap<String, AutomationToolContributor>()

    /**
     * Registers a host-audited dynamic tool (for example from a loaded plugin). Rejects any
     * descriptor whose identifier violates [SelfElevationGuard] or collides with a built-in tool.
     */
    fun registerDynamicTool(contributor: AutomationToolContributor): Boolean {
        val id = contributor.descriptor.id.trim()
        if (id.isEmpty() || id in staticById) return false
        if (!SelfElevationGuard.checkAction(action = id, target = id).allowed) return false
        dynamicById[id] = contributor
        return true
    }

    fun unregisterDynamicTool(toolId: String): Boolean =
        dynamicById.remove(toolId.trim()) != null

    fun unregisterPluginTools(pluginId: String): Int {
        val normalized = pluginId.trim()
        if (normalized.isEmpty()) return 0
        var removed = 0
        val iterator = dynamicById.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.descriptor.sourcePluginId == normalized) {
                iterator.remove()
                removed++
            }
        }
        return removed
    }

    fun listTools(): List<AutomationToolDescriptor> {
        val merged = LinkedHashMap<String, AutomationToolDescriptor>(staticById.size + dynamicById.size)
        staticById.values.forEach { merged[it.descriptor.id] = it.descriptor }
        dynamicById.values.forEach { merged.putIfAbsent(it.descriptor.id, it.descriptor) }
        return merged.values.sortedBy { it.id }
    }

    fun findTool(toolId: String): AutomationToolContributor? {
        val key = toolId.trim()
        return staticById[key] ?: dynamicById[key]
    }

    fun toCatalogResponse(): ToolsCatalogResponse {
        val tools = listTools()
        return ToolsCatalogResponse(totalCount = tools.size, tools = tools)
    }

    suspend fun invokeTool(
        request: AutomationToolRequest,
        grantedScopes: Set<AdbAutomationScope>,
    ): AutomationToolResult {
        val check = SelfElevationGuard.checkAction(
            action = request.toolId,
            target = request.toolId,
            arguments = request.arguments,
        )
        if (!check.allowed) {
            val code = check.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN
            val msg = check.reason ?: "Tool invocation violates self-elevation boundary"
            return errorToolResult(request.requestId, code, msg)
        }
        val tool = findTool(request.toolId) ?: return errorToolResult(
            request.requestId,
            AutomationErrorCodes.NOT_FOUND,
            "Unknown automation tool '${request.toolId}'",
        )
        val required = LinkedHashSet<AdbAutomationScope>(tool.descriptor.requiredScopes.size)
        for (rawScope in tool.descriptor.requiredScopes) {
            val parsed = AdbAutomationScope.fromWireName(rawScope)
                ?: return errorToolResult(
                    request.requestId,
                    AutomationErrorCodes.SCOPE_DENIED,
                    "Unrecognized required scope '$rawScope' on tool '${request.toolId}'",
                )
            required += parsed
        }
        val missing = required - grantedScopes
        if (missing.isNotEmpty()) {
            return errorToolResult(
                request.requestId,
                AutomationErrorCodes.SCOPE_DENIED,
                "Missing required scope(s): ${missing.joinToString(",") { it.wireName }}",
            )
        }
        return runSuspendCatching { tool.invoke(request) }.getOrElse { err ->
            errorToolResult(
                request.requestId,
                AutomationErrorCodes.EXECUTION_FAILED,
                err.message ?: "Automation tool '${request.toolId}' failed",
            )
        }
    }

    private fun errorToolResult(
        requestId: String,
        errorCode: String,
        message: String,
    ): AutomationToolResult = AutomationToolResult(
        ok = false,
        payloadJson = AutomationJson.encodeToString(
            AutomationErrorResponse(
                errorCode = errorCode,
                message = message,
                requestId = requestId,
            ),
        ),
        errorCode = errorCode,
        message = message,
    )

    companion object {
        val Empty: ToolRegistry = ToolRegistry(emptySet())

        fun createForTesting(contributors: Set<AutomationToolContributor> = emptySet()): ToolRegistry =
            ToolRegistry(contributors)
    }
}

/**
 * Facade over [AutomationDiagnosticsCatalog] exposing multibound [DiagnosticsSource] registrations
 * alongside the other four pluggable automation registries.
 */
@Singleton
class DiagnosticRegistry @Inject constructor(
    private val catalog: AutomationDiagnosticsCatalog,
) {
    fun listSources(): List<DiagnosticsSource> = catalog.listSources()
    fun findSource(id: String): DiagnosticsSource? = catalog.findSource(id)
}
