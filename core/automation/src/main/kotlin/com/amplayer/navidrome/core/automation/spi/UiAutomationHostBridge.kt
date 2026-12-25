package com.amplayer.navidrome.core.automation.spi

import com.amplayer.navidrome.core.automation.navigation.UiCandidateItem
import com.amplayer.navidrome.core.automation.navigation.UiChildItem
import com.amplayer.navidrome.core.automation.navigation.UiExecutionMode
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiRectDp
import com.amplayer.navidrome.core.automation.navigation.UiVisibleElement

/**
 * Coarse source family used by the UI navigation planner to determine target availability
 * without exposing concrete source or server domain models to `:core:automation`.
 */
enum class UiSourceKind {
    SUBSONIC,
    LOCAL,
    PLUGIN,
    NONE,
}

/**
 * Immutable snapshot of the host UI hierarchy, overlays, viewport insets, and active source
 * read by the navigation planner and automation engine.
 */
data class UiHostSnapshot(
    val revision: Long = 0L,
    val currentPage: String = "home",
    val currentTab: String = "home",
    val currentEntityId: String? = null,
    val currentSectionId: String? = null,
    val isPlayerExpanded: Boolean = false,
    val isQueueOpen: Boolean = false,
    val isLyricsOpen: Boolean = false,
    val isLyricsShareOpen: Boolean = false,
    val isSettingsOpen: Boolean = false,
    val settingsSubPage: String? = null,
    val isServersOpen: Boolean = false,
    val isLicensesOpen: Boolean = false,
    val isDownloadsOpen: Boolean = false,
    val activeOverlay: String? = null,
    val openMenuOwner: String? = null,
    val blockingDialogTag: String? = null,
    val searchQuery: String? = null,
    val activeSearchTab: String? = null,
    val activeSourceId: String? = null,
    val activeSourceKind: UiSourceKind = UiSourceKind.NONE,
    val isLoggedIn: Boolean = true,
    val hasLocalSource: Boolean = false,
    val unavailableTargets: Set<String> = emptySet(),
    val unavailableTargetReasons: Map<String, String> = emptyMap(),
    val loginRequiredTargets: Set<String> = emptySet(),
    val density: Float = 1f,
    val viewportHeightPx: Float = 0f,
    val topInsetPx: Float = 0f,
    val bottomInsetPx: Float = 0f,
    val imeInsetPx: Float = 0f,
    val settled: Boolean = true,
    val settleReason: String? = null,
    val serverKind: String = when (activeSourceKind) {
        UiSourceKind.LOCAL -> "local_folder"
        UiSourceKind.PLUGIN -> "plugin"
        UiSourceKind.SUBSONIC -> "legacy_subsonic"
        UiSourceKind.NONE -> "none"
    },
    val pluginPackageId: String? = null,
    val pluginInstanceId: String? = null,
    val installedPluginCount: Int = 0,
    val hasPendingLegacyMigration: Boolean = false,
    val supportsFullCatalogSync: Boolean = activeSourceKind == UiSourceKind.LOCAL || activeSourceKind == UiSourceKind.SUBSONIC,
    val supportsMusicFolders: Boolean = activeSourceKind == UiSourceKind.SUBSONIC,
    val supportsPodcasts: Boolean = activeSourceKind == UiSourceKind.SUBSONIC,
    val supportsShareManagement: Boolean = activeSourceKind == UiSourceKind.SUBSONIC,
    val supportsDailyRecommendations: Boolean = activeSourceKind == UiSourceKind.LOCAL || activeSourceKind == UiSourceKind.SUBSONIC,
)

/**
 * Outcome returned by [UiAutomationHostBridge.executeStep] for a single planned navigation step.
 */
data class UiStepExecutionOutcome(
    val ok: Boolean,
    val executionMode: UiExecutionMode = UiExecutionMode.SEMANTIC_CALLBACK,
    val newPage: String? = null,
    val actualAlignErrorDp: Float? = null,
    val entryId: String? = null,
    val menuOwner: String? = null,
    val boundsDp: UiRectDp? = null,
    val candidates: List<UiCandidateItem> = emptyList(),
    val errorCode: String? = null,
    val message: String? = null,
)

/**
 * Outcome returned by [UiAutomationHostBridge.executeAction] for a single UI action.
 */
data class UiActionExecutionOutcome(
    val ok: Boolean,
    val actionExecuted: Boolean = false,
    val executionMode: UiExecutionMode = UiExecutionMode.SEMANTIC_CALLBACK,
    val visible: Boolean? = null,
    val enabled: Boolean? = null,
    val checked: Boolean? = null,
    val selected: Boolean? = null,
    val value: String? = null,
    val boundsDp: UiRectDp? = null,
    val entryId: String? = null,
    val menuOwner: String? = null,
    val candidates: List<UiCandidateItem> = emptyList(),
    val mutationCommitted: Boolean = false,
    val committedTargetKind: String? = null,
    val committedSanitizedSummary: String? = null,
    val errorCode: String? = null,
    val message: String? = null,
)

/**
 * Collapsing sticky header scroll metrics exposed for `library.header.title` alignment verification.
 */
data class UiStickyMetrics(
    val currentScrollPx: Float,
    val collapseStartPx: Float,
    val pinThresholdPx: Float,
    val collapseEndPx: Float,
    val isPinned: Boolean,
)

/**
 * Live inspection snapshot of a single UI target.
 */
data class UiTargetInspection(
    val found: Boolean = false,
    val visible: Boolean = false,
    val enabled: Boolean = false,
    val checked: Boolean? = null,
    val selected: Boolean? = null,
    val occluded: Boolean = false,
    val settled: Boolean = true,
    val settleReason: String? = null,
    val activeOverlay: String? = null,
    val label: String? = null,
    val entryId: String? = null,
    val menuOwner: String? = null,
    val boundsDp: UiRectDp? = null,
    val actualAlignErrorDp: Float? = null,
    val candidates: List<UiCandidateItem> = emptyList(),
    val stickyMetrics: UiStickyMetrics? = null,
    val properties: Map<String, String> = emptyMap(),
)

/**
 * Page of child items returned by [UiAutomationHostBridge.listChildren].
 */
data class UiChildrenPage(
    val loading: Boolean = false,
    val nextCursor: String? = null,
    val items: List<UiChildItem> = emptyList(),
    val totalCount: Int = items.size,
    val cachedCount: Int? = null,
    val isPartial: Boolean = false,
)

/**
 * Host application SPI implemented by `:app` to execute semantic navigation steps, inspect
 * visible UI targets, list dynamic children, await layout/transition settle, and invoke UI actions.
 */
interface UiAutomationHostBridge {
    fun currentSnapshot(): UiHostSnapshot

    fun listVisibleElements(): List<UiVisibleElement>

    suspend fun listChildren(
        parentId: String,
        params: Map<String, String> = emptyMap(),
    ): UiChildrenPage

    suspend fun executeStep(step: UiNavStepSpec): UiStepExecutionOutcome

    suspend fun waitForSettled(timeoutMs: Long = DEFAULT_SETTLE_TIMEOUT_MS): Boolean

    suspend fun waitForSettledWithReason(timeoutMs: Long = DEFAULT_SETTLE_TIMEOUT_MS): Pair<Boolean, String> {
        val settled = waitForSettled(timeoutMs)
        return settled to if (settled) "settled" else "transition_timeout"
    }

    suspend fun inspectTarget(
        targetId: String,
        params: Map<String, String> = emptyMap(),
    ): UiTargetInspection

    suspend fun executeAction(
        targetId: String,
        action: String,
        params: Map<String, String> = emptyMap(),
    ): UiActionExecutionOutcome

    companion object {
        const val DEFAULT_SETTLE_TIMEOUT_MS: Long = 3_000L
    }
}
