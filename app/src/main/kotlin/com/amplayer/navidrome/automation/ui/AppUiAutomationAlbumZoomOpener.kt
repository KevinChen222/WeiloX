package com.amplayer.navidrome.automation.ui

import androidx.compose.runtime.withFrameNanos
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner

/**
 * Resolves and clicks a mounted album card (`library.albums.item`, `home.section.item`, or
 * `home.hero.card`) so `goto library.album.detail` traverses the real shared-element Zoom anchor
 * (`openAlbumWithZoom`) instead of bypassing card bounds via horizontal route push.
 */
internal object AppUiAutomationAlbumZoomOpener {

    private const val TARGET_LIBRARY_ALBUMS_ITEM = "library.albums.item"
    private const val TARGET_HOME_SECTION_ITEM = "home.section.item"
    private const val TARGET_HOME_HERO_CARD = "home.hero.card"

    suspend fun tryOpenAlbumViaZoomCard(
        registry: UiAutomationRegistry,
        scrollExecutor: AppUiAutomationScrollExecutor,
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
        resolvedAlbumId: String,
    ): Boolean = tryOpenAlbumViaZoomCard(
        registry = registry,
        currentPage = resolveHostPage(bindings).currentPage,
        viewportHeightPx = bindings.viewportHeightPxProvider(),
        params = params,
        resolvedAlbumId = resolvedAlbumId,
        scrollToLibraryAlbumItem = { lookupParams ->
            scrollExecutor.executeScrollToTarget(
                bindings = bindings,
                step = UiNavStepSpec(
                    step = 1,
                    action = UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
                    from = "library.albums",
                    to = TARGET_LIBRARY_ALBUMS_ITEM,
                    targetId = TARGET_LIBRARY_ALBUMS_ITEM,
                    params = lookupParams,
                ),
            )
            withFrameNanos { }
        },
    )

    internal suspend fun tryOpenAlbumViaZoomCard(
        registry: UiAutomationRegistry,
        currentPage: String,
        viewportHeightPx: Float,
        params: Map<String, String>,
        resolvedAlbumId: String,
        scrollToLibraryAlbumItem: suspend (Map<String, String>) -> Unit = {},
    ): Boolean {
        if (params["noZoom"]?.trim()?.equals("true", ignoreCase = true) == true) return false
        val lookupParams = (params - "index") + ("albumId" to resolvedAlbumId)
        return when (currentPage) {
            "library.albums" -> {
                var match = findClickableCard(
                    registry = registry,
                    targetId = TARGET_LIBRARY_ALBUMS_ITEM,
                    lookupParams = lookupParams,
                    viewportHeightPx = viewportHeightPx,
                    requireVisible = true,
                )
                if (match == null) {
                    scrollToLibraryAlbumItem(lookupParams)
                    match = findClickableCard(
                        registry = registry,
                        targetId = TARGET_LIBRARY_ALBUMS_ITEM,
                        lookupParams = lookupParams,
                        viewportHeightPx = viewportHeightPx,
                        requireVisible = false,
                    )
                }
                invokeClick(match)
            }
            "home" -> {
                val match = findClickableCard(
                    registry = registry,
                    targetId = TARGET_HOME_SECTION_ITEM,
                    lookupParams = lookupParams,
                    viewportHeightPx = viewportHeightPx,
                    requireVisible = false,
                ) ?: findClickableCard(
                    registry = registry,
                    targetId = TARGET_HOME_HERO_CARD,
                    lookupParams = lookupParams,
                    viewportHeightPx = viewportHeightPx,
                    requireVisible = false,
                )
                invokeClick(match)
            }
            else -> false
        }
    }

    private fun invokeClick(target: RegisteredUiTarget?): Boolean {
        val click = target?.onClick ?: return false
        click.invoke()
        return true
    }

    private fun findClickableCard(
        registry: UiAutomationRegistry,
        targetId: String,
        lookupParams: Map<String, String>,
        viewportHeightPx: Float,
        requireVisible: Boolean,
    ): RegisteredUiTarget? {
        val matches = AppUiAutomationDetailAndServerSupport
            .filterTargetsWithParams(registry.findTargetsById(targetId), lookupParams)
            .filter { it.onClick != null && it.enabled }
        if (matches.isEmpty()) return null
        val visible = matches.firstOrNull { isTargetVisible(it, viewportHeightPx) }
        return if (requireVisible) visible else (visible ?: matches.firstOrNull())
    }

    private fun isTargetVisible(target: RegisteredUiTarget, viewportHeightPx: Float): Boolean {
        val bounds = target.boundsPx ?: return false
        if (bounds.isEmpty) return false
        return viewportHeightPx <= 0f || (bounds.bottom > 0f && bounds.top < viewportHeightPx)
    }
}
