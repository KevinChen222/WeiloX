package com.amplayer.navidrome.core.automation.navigation

import com.amplayer.navidrome.core.automation.protocol.AUTOMATION_PROTOCOL_VERSION
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val UI_NAVIGATION_SCHEMA_VERSION: Int = 1

/**
 * Machine-readable error codes specific to UI navigation, targeting, waiting, and assertions.
 */
object UiNavErrorCodes {
    const val STALE_TARGET: String = "stale_target"
    const val BLOCKED_BY_DIALOG: String = "blocked_by_dialog"
    const val REQUIRES_LOGIN: String = "requires_login"
    const val UNAVAILABLE_FOR_SOURCE: String = "unavailable_for_source"
    const val MISSING_REQUIRED_PARAM: String = "missing_required_param"
    const val AMBIGUOUS_TARGET: String = "ambiguous_target"
    const val BUSY: String = "busy"
    const val TARGET_NOT_FOUND: String = "target_not_found"
    const val TIMEOUT: String = "timeout"
    const val ASSERTION_FAILED: String = "assertion_failed"
    const val BRIDGE_UNAVAILABLE: String = "bridge_unavailable"
    const val STEP_FAILED: String = "step_failed"
    const val INVALID_ARGUMENT: String = "invalid_argument"
    const val UNSUPPORTED_ACTION: String = "unsupported_action"
}

/**
 * Canonical status tokens emitted in [UiNavigationResult.status] and [UiNavigationResult.navigationStatus].
 */
object UiNavStatuses {
    const val OK: String = "ok"
    const val ALREADY_THERE: String = "already_there"
    const val COORDS_RETURNED: String = "coords_returned"
    const val SUCCEEDED: String = "succeeded"
    const val FAILED: String = "failed"
    const val BUSY: String = "busy"
    const val USER_INTERRUPTED: String = "user_interrupted"
    const val CANCELLED: String = "cancelled"
    const val INTERRUPTED: String = "interrupted"
    const val IDLE: String = "idle"
}

/**
 * Canonical action verbs accepted by `act`.
 */
object UiNavActions {
    const val CLICK: String = "click"
    const val LONG_CLICK: String = "long_click"
    const val SCROLL: String = "scroll"
    const val DRAG: String = "drag"
    const val EDGE_BACK: String = "edge_back"
    const val BACK: String = "back"
    const val INPUT_TEXT: String = "input_text"
    const val SET_SLIDER: String = "set_slider"
    const val SET_OPTION: String = "set_option"
    const val DISMISS: String = "dismiss"
    const val SUBMIT: String = "submit"

    val ALL: Set<String> = setOf(CLICK, LONG_CLICK, SCROLL, DRAG, EDGE_BACK, BACK, INPUT_TEXT, SET_SLIDER, SET_OPTION, DISMISS, SUBMIT)
}

/**
 * Axis-aligned bounding rectangle in density-independent pixels (dp).
 */
@Serializable
data class UiRectDp(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val widthDp: Float get() = (right - left).coerceAtLeast(0f)
    val heightDp: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerXDp: Float get() = left + widthDp * 0.5f
    val centerYDp: Float get() = top + heightDp * 0.5f
    val isEmpty: Boolean get() = right <= left || bottom <= top
}

/**
 * Viewport alignment mode requested when scrolling an item into view.
 */
@Serializable
enum class UiAlignMode(val wireName: String) {
    @SerialName("start")
    START("start"),

    @SerialName("center")
    CENTER("center"),

    @SerialName("end")
    END("end"),

    @SerialName("nearest")
    NEAREST("nearest"),
    ;

    companion object {
        private val byWireName: Map<String, UiAlignMode> = entries.associateBy { it.wireName }

        fun fromWireName(raw: String?): UiAlignMode? =
            raw?.trim()?.lowercase(Locale.ROOT)?.let(byWireName::get)
    }
}

/**
 * Indicates whether a navigation step or action ran via semantic callback or returned target bounds.
 */
@Serializable
enum class UiExecutionMode(val wireName: String) {
    @SerialName("semantic_callback")
    SEMANTIC_CALLBACK("semantic_callback"),

    @SerialName("coords_returned")
    COORDS_RETURNED("coords_returned"),
}

/**
 * Parameter specification for a discoverable UI target.
 */
@Serializable
data class UiTargetParamSpec(
    val name: String,
    val type: String,
    val required: Boolean = false,
    val description: String = "",
    val allowedValues: List<String> = emptyList(),
    val min: Double? = null,
    val max: Double? = null,
)

/**
 * Descriptor for a canonical UI navigation or interaction target.
 */
@Serializable
data class UiTargetDescriptor(
    val id: String,
    val category: String,
    val description: String,
    val params: List<UiTargetParamSpec> = emptyList(),
    val supportedActions: List<String> = emptyList(),
    val supportedVia: List<String> = emptyList(),
    val reachable: Boolean = true,
    val unavailableReason: String? = null,
    val unreachableReason: String? = null,
    val requiresLogin: Boolean = false,
    val protectedFromMutation: Boolean = false,
    val type: String = "custom",
)

/**
 * Paginated response returned by `GET /v1/targets`.
 */
@Serializable
data class UiTargetsResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val revision: Long = 0L,
    val totalCount: Int,
    val nextCursor: String? = null,
    val targets: List<UiTargetDescriptor>,
)

/**
 * Detail response returned by `GET /v1/targets/<targetId>`.
 */
@Serializable
data class UiTargetDetailResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val revision: Long = 0L,
    val target: UiTargetDescriptor,
)

/**
 * Live element currently visible in the active viewport or overlay.
 */
@Serializable
data class UiVisibleElement(
    val targetId: String,
    val role: String,
    val label: String? = null,
    val dataId: String? = null,
    val entryId: String? = null,
    val occurrence: Int? = null,
    val boundsDp: UiRectDp? = null,
    val occluded: Boolean = false,
    val enabled: Boolean = true,
    val checked: Boolean? = null,
    val selected: Boolean? = null,
    val interactive: Boolean = true,
    val menuOwner: String? = null,
    val tempRef: String? = null,
)

/**
 * Response returned by `GET /v1/visible`.
 */
@Serializable
data class UiVisibleResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val revision: Long = 0L,
    val page: String? = null,
    val activeOverlay: String? = null,
    val elements: List<UiVisibleElement>,
)

/**
 * Child item returned under a parent container such as a playlist, album list, or section.
 */
@Serializable
data class UiChildItem(
    val id: String,
    val entryId: String? = null,
    val title: String,
    val subtitle: String? = null,
    val occurrence: Int = 1,
    val targetId: String,
    val params: Map<String, String> = emptyMap(),
    val reachable: Boolean = true,
)

/**
 * Response returned by `GET /v1/children/<parentId>`.
 */
@Serializable
data class UiChildrenResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val revision: Long = 0L,
    val parentId: String,
    val loading: Boolean = false,
    val nextCursor: String? = null,
    val totalCount: Int = 0,
    val cachedCount: Int? = null,
    val isPartial: Boolean = false,
    val items: List<UiChildItem>,
)

/**
 * Single planned navigation step produced by [UiNavigationPlanner].
 */
@Serializable
data class UiNavStepSpec(
    val step: Int,
    val action: String,
    val from: String,
    val to: String,
    val targetId: String? = null,
    val params: Map<String, String> = emptyMap(),
)

/**
 * Executed navigation step record included in [UiNavigationResult].
 */
@Serializable
data class UiNavStepRecord(
    val step: Int,
    val action: String,
    val from: String,
    val to: String,
    val durationMs: Long = 0L,
    val executionMode: UiExecutionMode = UiExecutionMode.SEMANTIC_CALLBACK,
)

/**
 * Response returned by `call plan`.
 */
@Serializable
data class UiPlanResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val revision: Long = 0L,
    val from: String,
    val targetId: String,
    val reachable: Boolean,
    val missingParams: List<String> = emptyList(),
    val blockerCode: String? = null,
    val blockerReason: String? = null,
    val steps: List<UiNavStepSpec> = emptyList(),
)

/**
 * Candidate item surfaced when multiple entries share the same title or track identifier.
 */
@Serializable
data class UiCandidateItem(
    val entryId: String? = null,
    val occurrence: Int,
    val title: String,
    val subtitle: String? = null,
    val index: Int = 0,
)

/**
 * Unified result payload returned by `goto` and `act`.
 */
@Serializable
data class UiNavigationResult(
    val schemaVersion: Int = UI_NAVIGATION_SCHEMA_VERSION,
    val requestId: String? = null,
    val ok: Boolean,
    val status: String,
    val navigationStatus: String,
    val captureStatus: String = UiNavStatuses.IDLE,
    val revision: Long = 0L,
    val from: String? = null,
    val page: String? = null,
    val targetId: String,
    val args: Map<String, String> = emptyMap(),
    val steps: List<UiNavStepRecord> = emptyList(),
    val visible: Boolean = false,
    val enabled: Boolean = false,
    val checked: Boolean? = null,
    val selected: Boolean? = null,
    val value: String? = null,
    val settled: Boolean = false,
    val settleReason: String? = null,
    val actionExecuted: Boolean = false,
    val executionMode: UiExecutionMode? = null,
    val actualAlignErrorDp: Float? = null,
    val entryId: String? = null,
    val menuOwner: String? = null,
    val candidates: List<UiCandidateItem> = emptyList(),
    val boundsDp: UiRectDp? = null,
    val albumZoomUsed: Boolean? = null,
    val failedStep: Int? = null,
    val errorCode: String? = null,
    val message: String? = null,
)

/**
 * Response returned by `call wait`.
 */
@Serializable
data class UiWaitResponse(
    val ok: Boolean,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val condition: String,
    val met: Boolean,
    val targetId: String? = null,
    val expected: String? = null,
    val actual: String? = null,
    val waitedMs: Long = 0L,
    val errorCode: String? = null,
)

/**
 * Single property assertion check inside [UiAssertResponse].
 */
@Serializable
data class UiAssertCheck(
    val property: String,
    val expected: String,
    val actual: String? = null,
    val passed: Boolean,
)

/**
 * Response returned by `call assert`.
 */
@Serializable
data class UiAssertResponse(
    val ok: Boolean,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val okAssertion: Boolean,
    val targetId: String,
    val checks: List<UiAssertCheck>,
)

/**
 * Manifest entry documenting automation coverage for a route, subpage, modal, or player surface.
 */
@Serializable
data class UiFeatureCoverageEntry(
    val routeOrFeature: String,
    val targetId: String,
    val discoverable: Boolean,
    val reachable: Boolean,
    val actionable: Boolean,
    val notes: String = "",
)
