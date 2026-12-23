package com.amplayer.navidrome.core.automation.registry

import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiTargetDescriptor
import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.protocol.AUTOMATION_PROTOCOL_VERSION
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiSourceKind
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * Built-in semantic target archetypes providing default discoverable action sets without
 * requiring per-control action boilerplate.
 */
enum class AutomationTargetType(
    val wireName: String,
    val defaultActions: List<String>,
) {
    BUTTON("button", listOf("click", "long_click")),
    SWITCH("switch", listOf("read", "enable", "disable", "toggle")),
    SLIDER("slider", listOf("read", "set")),
    LIST("list", listOf("locate", "scroll", "paginate")),
    TEXT_FIELD("text_field", listOf("read", "input_text", "clear")),
    ALBUM_CARD("album_card", listOf("open", "long_click")),
    DIALOG("dialog", listOf("read", "confirm", "cancel")),
    SECTION("section", listOf("locate", "scroll")),
    PAGE("page", listOf("open", "scroll", "back")),
    MENU_ITEM("menu_item", listOf("click", "read")),
    CUSTOM("custom", listOf("click")),
    ;

    companion object {
        private val byWireName: Map<String, AutomationTargetType> = entries.associateBy { it.wireName }

        fun fromWireName(raw: String?): AutomationTargetType? =
            raw?.trim()?.lowercase(Locale.ROOT)?.let(byWireName::get)
    }
}

/**
 * Classification of state impact declared by a self-describing automation tool.
 */
enum class ToolSideEffectLevel(val wireName: String) {
    READ_ONLY("read_only"),
    LOCAL_STATE("local_state"),
    REMOTE_WRITE("remote_write"),
    DESTRUCTIVE("destructive"),
    ;

    companion object {
        private val byWireName: Map<String, ToolSideEffectLevel> = entries.associateBy { it.wireName }

        fun fromWireName(raw: String?): ToolSideEffectLevel? =
            raw?.trim()?.lowercase(Locale.ROOT)?.let(byWireName::get)
    }
}

/**
 * Metadata describing a custom action adapter beyond built-in [AutomationTargetType] defaults.
 */
data class AutomationActionAdapterDescriptor(
    val action: String,
    val description: String,
    val targetTypes: List<String> = emptyList(),
    val params: List<UiTargetParamSpec> = emptyList(),
)

/**
 * Multibound SPI (`@IntoSet`) for custom UI actions beyond built-in [AutomationTargetType] defaults.
 */
interface AutomationActionAdapter {
    val adapterId: String
    val descriptor: AutomationActionAdapterDescriptor

    fun supports(
        targetId: String,
        targetType: AutomationTargetType,
        action: String,
    ): Boolean = action.equals(descriptor.action, ignoreCase = true) &&
        (descriptor.targetTypes.isEmpty() || targetType.wireName in descriptor.targetTypes)

    suspend fun execute(
        targetId: String,
        action: String,
        params: Map<String, String>,
    ): UiActionExecutionOutcome
}

/**
 * Multibound SPI (`@IntoSet`) allowing feature modules to contribute [UiTargetDescriptor]s
 * without editing the central target catalog.
 */
interface TargetCatalogContributor {
    val contributorId: String
    fun targets(): List<UiTargetDescriptor>
}

/**
 * Directed navigation transition edge connecting a feature page or target to its parent node.
 */
data class NavigationNodeEdge(
    val nodeId: String,
    val parentId: String,
    val entryAction: String,
    val requiredParams: List<String> = emptyList(),
    val requiredSourceKinds: Set<UiSourceKind> = emptySet(),
    val requiresLogin: Boolean = false,
    val entryParams: Map<String, String> = emptyMap(),
)

/**
 * Multibound SPI (`@IntoSet`) allowing new pages to declare parent edges so [UiNavigationPlanner]
 * automatically plans paths to them without modifying core planner code.
 */
interface NavigationNodeContributor {
    val contributorId: String
    fun edges(): List<NavigationNodeEdge>
}

/**
 * Multibound SPI (`@IntoSet`) allowing feature modules to execute custom navigation steps
 * declared by [NavigationNodeContributor] without modifying central step executors.
 */
interface NavigationStepHandler {
    val handlerId: String
    fun supports(step: UiNavStepSpec): Boolean
    suspend fun execute(step: UiNavStepSpec): UiStepExecutionOutcome
}

/**
 * Self-describing business tool descriptor exposed over `/v1/tools` and consumed identically
 * by ADB and loopback MCP transports.
 */
@Serializable
data class AutomationToolDescriptor(
    val id: String,
    val description: String,
    val parametersSchema: List<UiTargetParamSpec> = emptyList(),
    val returnSchema: String = "json",
    val requiredScopes: List<String> = emptyList(),
    val sideEffectLevel: String = ToolSideEffectLevel.READ_ONLY.wireName,
    val sourcePluginId: String? = null,
)

/**
 * Request envelope delivered to an [AutomationToolContributor].
 */
data class AutomationToolRequest(
    val requestId: String,
    val toolId: String,
    val arguments: Map<String, String> = emptyMap(),
)

/**
 * Structured outcome returned by an [AutomationToolContributor].
 */
data class AutomationToolResult(
    val ok: Boolean,
    val payloadJson: String,
    val errorCode: String? = null,
    val message: String? = null,
    val mutationCommitted: Boolean = false,
)

/**
 * Multibound SPI (`@IntoSet`) for self-describing business tools, including host-audited plugin tools.
 */
interface AutomationToolContributor {
    val descriptor: AutomationToolDescriptor
    suspend fun invoke(request: AutomationToolRequest): AutomationToolResult
}

/**
 * Serializable summary of a registered [AutomationActionAdapter] returned by `/v1/actions`.
 */
@Serializable
data class ActionAdapterSummaryDto(
    val adapterId: String,
    val action: String,
    val description: String,
    val targetTypes: List<String> = emptyList(),
    val params: List<UiTargetParamSpec> = emptyList(),
)

/**
 * Discovery payload returned by `GET /v1/actions`.
 */
@Serializable
data class ActionsCatalogResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val targetTypeDefaults: Map<String, List<String>>,
    val customAdapters: List<ActionAdapterSummaryDto> = emptyList(),
)

/**
 * Discovery payload returned by `GET /v1/tools`.
 */
@Serializable
data class ToolsCatalogResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val totalCount: Int,
    val tools: List<AutomationToolDescriptor>,
)
