package com.amplayer.navidrome.automation.ui

import androidx.compose.runtime.withFrameNanos
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.ui.navigation.AppShellModalOverlay
import com.amplayer.navidrome.ui.settings.SettingsSubPage
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Overlay, settings-subpage settle, downloads anchor-entry, and artist section-all step
 * executors split from [AppUiAutomationStepExecutor] to keep both files concise.
 */
internal object AppUiAutomationOverlaySteps {

    private const val SUBPAGE_MOUNT_TIMEOUT_MS: Long = 800L
    private const val POLL_STEP_MS: Long = 20L

    suspend fun executeOpenSettingsSubPage(
        registry: UiAutomationRegistry,
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
    ): UiStepExecutionOutcome {
        val raw = params["subPage"]?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val target = SettingsSubPage.fromSubPageParam(raw)
            ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Unknown settings subpage '$raw'")
        bindings.settingsSheetController.openSubPage(target)
        val pageId = target.automationPageId
        if (target != SettingsSubPage.ROOT) {
            // Wait for IosParallaxNavHost to compose and lay out the subpage and register its
            // scroll container/target before returning so follow-up scroll/inspect calls never race.
            withTimeoutOrNull(SUBPAGE_MOUNT_TIMEOUT_MS) {
                while (true) {
                    val hasContainer = registry.findScrollContainer(pageId) != null
                    val hasMeasuredTarget = registry.findTargetsById(pageId).any { t ->
                        val r = t.boundsPx
                        r != null && !r.isEmpty
                    }
                    if (hasContainer && (hasMeasuredTarget || !target.protectedFromMutation)) break
                    delay(POLL_STEP_MS)
                }
            }
            withFrameNanos { }
            withFrameNanos { }
        }
        return ok(bindings)
    }

    suspend fun executeOpenDownloads(
        registry: UiAutomationRegistry,
        scrollExecutor: AppUiAutomationScrollExecutor,
        bindings: AppShellAutomationBindings,
    ): UiStepExecutionOutcome {
        // Traverse the real Library Downloads row click when present so mochiCardExpandRegistry
        // captures the transition source anchor instead of bypassing motion transitions.
        var downloadsRow = registry.findTargetsById("library.row.downloads").firstOrNull { it.onClick != null }
        if (downloadsRow == null && resolveHostPage(bindings).currentPage == "library") {
            scrollExecutor.executeScrollToTarget(
                bindings,
                UiNavStepSpec(1, UiNavigationPlanner.STEP_SCROLL_TO_TARGET, "library", "library.row.downloads", "library.row.downloads"),
            )
            downloadsRow = registry.findTargetsById("library.row.downloads").firstOrNull { it.onClick != null }
        }
        if (downloadsRow?.onClick != null) {
            downloadsRow.onClick.invoke()
        } else {
            bindings.navState.openDownloadsFrom(
                returnTarget = AppShellModalOverlay.NONE,
                onRefreshStorageStats = bindings.downloadsViewModel::refreshStorageStats,
            )
        }
        return ok(bindings)
    }

    suspend fun executeOpenLicenses(
        registry: UiAutomationRegistry,
        bindings: AppShellAutomationBindings,
    ): UiStepExecutionOutcome {
        val aboutBtn = registry.findTargetsById("settings.about.licenses").firstOrNull { it.onClick != null }
        if (aboutBtn?.onClick != null && bindings.navState.modalOverlay == AppShellModalOverlay.SETTINGS) {
            aboutBtn.onClick.invoke()
        } else {
            bindings.navState.openModal(AppShellModalOverlay.LICENSES, forward = true)
        }
        withTimeoutOrNull(SUBPAGE_MOUNT_TIMEOUT_MS) {
            while (bindings.navState.modalOverlay != AppShellModalOverlay.LICENSES ||
                registry.findScrollContainer("settings.licenses") == null
            ) {
                delay(POLL_STEP_MS)
            }
        }
        withFrameNanos { }
        return ok(bindings)
    }

    suspend fun executeOpenSectionAll(
        registry: UiAutomationRegistry,
        scrollExecutor: AppUiAutomationScrollExecutor,
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
    ): UiStepExecutionOutcome {
        val sectionId = params["sectionId"]?.trim()?.takeIf { it.isNotEmpty() }
        val title = params["title"]?.trim()?.takeIf { it.isNotEmpty() }
        val index = params["index"]?.trim()?.toIntOrNull()
        fun findHeader(): RegisteredUiTarget? {
            val headers = registry.findTargetsById("library.artist.detail.section_header").filter { it.onClick != null }
            return when {
                sectionId != null -> headers.firstOrNull { it.dataId == sectionId || it.entryId == sectionId }
                title != null -> headers.firstOrNull { it.label?.equals(title, ignoreCase = true) == true }
                    ?: headers.firstOrNull { it.label?.contains(title, ignoreCase = true) == true }
                index != null -> headers.getOrNull(index)
                else -> headers.firstOrNull()
            }
        }
        var header = findHeader()
        if (header == null) {
            scrollExecutor.executeScrollToTarget(
                bindings,
                UiNavStepSpec(
                    1,
                    UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
                    "library.artist.detail",
                    "library.artist.detail.section_header",
                    "library.artist.detail.section_header",
                    params,
                ),
            )
            header = findHeader()
        }
        val onClick = header?.onClick
            ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "No clickable artist section header found for params=$params")
        onClick.invoke()
        withTimeoutOrNull(SUBPAGE_MOUNT_TIMEOUT_MS) {
            while (registry.topLocalOverlay()?.overlayId != "library.artist.detail.section_all") {
                delay(POLL_STEP_MS)
            }
        }
        withFrameNanos { }
        return ok(bindings)
    }

    suspend fun executeOpenOverlayTrigger(
        registry: UiAutomationRegistry,
        bindings: AppShellAutomationBindings,
        triggerId: String,
        menuActionId: String,
        expectedOverlayId: String,
    ): UiStepExecutionOutcome {
        val trigger = registry.findTargetsById(triggerId).firstOrNull { it.onClick != null }
            ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Trigger '$triggerId' is not visible")
        trigger.onClick?.invoke()
        val menuReady = withTimeoutOrNull(SUBPAGE_MOUNT_TIMEOUT_MS) {
            while (resolveActiveContextMenu(bindings)?.isSettledOpen != true) delay(POLL_STEP_MS)
            true
        } ?: false
        if (!menuReady) return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Menu from '$triggerId' did not open")
        val invoked = resolveActiveContextMenu(bindings)?.invokeActionById(menuActionId) == true
        if (!invoked) return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Menu action '$menuActionId' not found")
        withTimeoutOrNull(SUBPAGE_MOUNT_TIMEOUT_MS) {
            while (registry.topLocalOverlay()?.overlayId != expectedOverlayId) delay(POLL_STEP_MS)
        }
        withFrameNanos { }
        return ok(bindings)
    }

    suspend fun executeOpenDirectPlayerOverlay(
        registry: UiAutomationRegistry,
        bindings: AppShellAutomationBindings,
        triggerId: String,
        expectedOverlayId: String,
    ): UiStepExecutionOutcome {
        val trigger = registry.findTargetsById(triggerId).firstOrNull { it.onClick != null }
            ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Player trigger '$triggerId' is not visible")
        trigger.onClick?.invoke()
        withTimeoutOrNull(SUBPAGE_MOUNT_TIMEOUT_MS) {
            while (registry.topLocalOverlay()?.overlayId != expectedOverlayId) delay(POLL_STEP_MS)
        }
        withFrameNanos { }
        return ok(bindings)
    }

    private fun ok(bindings: AppShellAutomationBindings): UiStepExecutionOutcome =
        UiStepExecutionOutcome(ok = true, newPage = resolveHostPage(bindings).currentPage)

    private fun fail(errorCode: String, message: String): UiStepExecutionOutcome =
        UiStepExecutionOutcome(ok = false, errorCode = errorCode, message = message)
}
