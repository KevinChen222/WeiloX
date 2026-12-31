package com.amplayer.navidrome.automation.ui

import androidx.compose.runtime.withFrameNanos
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Cohesive helper for canonical target-ID alias resolution, Library album-card redirect,
 * lyrics focus-mode bottom-chrome wake-up, and generic offscreen auto-scroll fallback.
 */
internal object AppUiAutomationTargetPrepSupport {

    private const val LYRICS_CONTROLS_WAKE_TIMEOUT_MS: Long = 500L

    private val ALBUM_DETAIL_CARD_REDIRECT_ACTIONS: Set<String> = setOf(
        UiNavActions.CLICK,
        UiNavActions.LONG_CLICK,
        "open",
        "read",
        "locate",
    )

    fun resolveAliasTargetId(
        registry: UiAutomationRegistry,
        bindings: AppShellAutomationBindings?,
        requestedId: String,
    ): String {
        if (registry.findTargetsById(requestedId).isNotEmpty()) return requestedId
        val page = bindings?.let(::resolveHostPage)
        return when (requestedId) {
            "player.queue.current" -> {
                val allowed = page == null || page.isQueueOpen
                if (allowed && registry.findTargetsById("player.subview.header.current").isNotEmpty()) {
                    "player.subview.header.current"
                } else {
                    requestedId
                }
            }
            "player.lyrics.more" -> {
                val allowed = page == null || page.isLyricsOpen
                if (allowed && registry.findTargetsById("player.subview.header.more").isNotEmpty()) {
                    "player.subview.header.more"
                } else {
                    requestedId
                }
            }
            "player.subview.header.current" -> {
                val allowed = page == null || page.isQueueOpen
                if (allowed && registry.findTargetsById("player.queue.current").isNotEmpty()) {
                    "player.queue.current"
                } else {
                    requestedId
                }
            }
            "player.subview.header.more" -> {
                val allowed = page == null || page.isLyricsOpen
                if (allowed && registry.findTargetsById("player.lyrics.more").isNotEmpty()) {
                    "player.lyrics.more"
                } else {
                    requestedId
                }
            }
            else -> requestedId
        }
    }

    fun resolveEffectiveActionTargetId(
        registry: UiAutomationRegistry,
        bindings: AppShellAutomationBindings?,
        requestedId: String,
        normalizedAction: String,
        params: Map<String, String>,
    ): String {
        if (requestedId == "library.album.detail" &&
            normalizedAction in ALBUM_DETAIL_CARD_REDIRECT_ACTIONS &&
            hasAlbumLocatorParams(params)
        ) {
            val onAlbumsPage = bindings != null && resolveHostPage(bindings).currentPage == "library.albums"
            val detachedHasAlbumCards = bindings == null &&
                registry.findTargetsById("library.album.detail").isEmpty() &&
                registry.findTargetsById("library.albums.item").isNotEmpty()
            if (onAlbumsPage || detachedHasAlbumCards) {
                return "library.albums.item"
            }
        }
        return resolveAliasTargetId(registry, bindings, requestedId)
    }

    suspend fun wakeAutoHidingPlayerControlsIfNeeded(
        registry: UiAutomationRegistry,
        bindings: AppShellAutomationBindings,
        normalizedId: String,
        params: Map<String, String>,
        currentMatches: List<RegisteredUiTarget>,
    ): Boolean {
        if (!bindings.playerSheetState.isExpanded || normalizedId !in PLAYER_AUTO_HIDING_CONTROLS) {
            return false
        }
        val np = bindings.nowPlayingUiController
        val needsWake = !np.isLyricsControlsShown ||
            registry.lyricsTelemetry.immersive ||
            currentMatches.isEmpty() ||
            currentMatches.none { it.enabled }
        if (needsWake) {
            np.wakeLyricsControls()
            withTimeoutOrNull(LYRICS_CONTROLS_WAKE_TIMEOUT_MS) {
                while (true) {
                    val ready = AppUiAutomationDetailAndServerSupport.filterTargetsWithParams(
                        registry.findTargetsById(normalizedId),
                        params,
                    )
                    if (ready.any { it.enabled } && np.isLyricsControlsShown) break
                    withFrameNanos { }
                }
            }
        }
        return true
    }

    suspend fun tryGenericAutoScrollForTarget(
        registry: UiAutomationRegistry,
        scrollExecutor: AppUiAutomationScrollExecutor,
        bindings: AppShellAutomationBindings,
        normalizedId: String,
        params: Map<String, String>,
    ) {
        val currentPage = resolveHostPage(bindings).currentPage
        val container = resolveOwningScrollContainer(
            targetId = normalizedId,
            currentPage = currentPage,
            containers = registry.snapshotScrollContainers(),
        )
        val hasSettingsFallback = container == null &&
            (currentPage == "settings" || currentPage.startsWith("settings.")) &&
            bindings.settingsSheetController.activeListState().layoutInfo.totalItemsCount > 0
        if (container != null || hasSettingsFallback) {
            scrollExecutor.executeScrollToTarget(
                bindings = bindings,
                step = UiNavStepSpec(
                    step = 1,
                    action = UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
                    from = currentPage,
                    to = normalizedId,
                    targetId = normalizedId,
                    params = params,
                ),
            )
            withFrameNanos { }
        }
    }

    private fun hasAlbumLocatorParams(params: Map<String, String>): Boolean =
        listOf("albumId", "entryId", "title", "index", "occurrence").any { !params[it].isNullOrBlank() }
}
