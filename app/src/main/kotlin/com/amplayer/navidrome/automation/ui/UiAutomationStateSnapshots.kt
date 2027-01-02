package com.amplayer.navidrome.automation.ui

import com.amplayer.navidrome.ui.navigation.AppShellModalOverlay
import com.amplayer.navidrome.ui.player.NowPlayingSubView
import java.util.Locale

internal val PLAYER_AUTO_HIDING_CONTROLS: Set<String> = setOf(
    "player.lyrics_button",
    "player.queue_button",
    "player.toolbox",
    "player.play_pause",
    "player.previous",
    "player.next",
    "player.seek_bar",
    "player.signal_path",
)

internal data class AutomationLicenseEntry(
    val id: String,
    val name: String,
    val version: String? = null,
    val licenses: List<String> = emptyList(),
)

internal data class AutomationLyricsTelemetry(
    val offsetMs: Long = 0L,
    val blurEnabled: Boolean = true,
    val immersive: Boolean = false,
    val showTranslation: Boolean = false,
    val showRomanization: Boolean = false,
    val hasTranslation: Boolean = false,
    val hasRomanization: Boolean = false,
    val hasFurigana: Boolean = false,
)

internal fun resolveActiveOverlayId(
    bindings: AppShellAutomationBindings,
    registry: UiAutomationRegistry,
): String? {
    val activeMenu = resolveActiveContextMenu(bindings)
    if (activeMenu != null && (activeMenu.isVisible || activeMenu.isSettledOpen)) {
        return activeMenu.activeAnchorId?.let { "context_menu:$it" } ?: "context_menu"
    }
    registry.topLocalOverlay()?.let { return it.overlayId }
    resolveShellBlockingDialogTag(bindings)?.let { return it }
    if (bindings.playerSheetState.isExpanded) {
        return if (bindings.nowPlayingUiController.showLyricsShareSheet) {
            "player.lyrics.share"
        } else {
            "player"
        }
    }
    val modalId = when (bindings.navState.modalOverlay) {
        AppShellModalOverlay.LICENSES -> "settings.licenses"
        AppShellModalOverlay.DOWNLOADS -> "library.downloads"
        AppShellModalOverlay.SETTINGS -> "settings"
        AppShellModalOverlay.SERVERS -> "servers"
        AppShellModalOverlay.NONE -> null
    }
    if (modalId != null) return modalId
    return AppUiAutomationDetailAndServerSupport.resolveAlbumZoomPage(bindings)?.page
}

internal fun resolveShellBlockingDialogTag(bindings: AppShellAutomationBindings): String? {
    if (bindings.serverSessionViewModel.pendingRemoval.value != null) return "server_removal_dialog"
    val vm = bindings.libraryBrowseViewModel
    return when {
        vm.artistPickerTargets.value.isNotEmpty() -> "artist_picker_dialog"
        vm.mediaInfoSong.value != null -> "media_info_dialog"
        vm.ratingSong.value != null -> "song_rating_dialog"
        else -> null
    }
}

internal fun isTargetOccludedByOverlay(
    targetId: String,
    bindings: AppShellAutomationBindings?,
    registry: UiAutomationRegistry,
): Boolean {
    if (bindings == null) return registry.occludingOverlayFor(targetId) != null
    val activeMenu = resolveActiveContextMenu(bindings)
    val np = bindings.nowPlayingUiController
    return isTargetOccludedByShellState(
        targetId = targetId,
        modalOverlay = bindings.navState.modalOverlay,
        playerExpanded = bindings.playerSheetState.isExpanded,
        activeMenuVisible = activeMenu != null && (activeMenu.isVisible || activeMenu.isSettledOpen),
        registry = registry,
        activeAlbumZoomPage = AppUiAutomationDetailAndServerSupport.resolveAlbumZoomPage(bindings)?.page,
        nowPlayingSubView = np.subView,
        isWideLayout = bindings.isWideLayout,
        lyricsControlsShown = np.isLyricsControlsShown,
    )
}

internal fun isTargetOccludedByShellState(
    targetId: String,
    modalOverlay: AppShellModalOverlay,
    playerExpanded: Boolean,
    activeMenuVisible: Boolean,
    registry: UiAutomationRegistry,
    activeAlbumZoomPage: String? = null,
    nowPlayingSubView: NowPlayingSubView = NowPlayingSubView.CONTROLS,
    isWideLayout: Boolean = false,
    lyricsControlsShown: Boolean = true,
): Boolean {
    if (registry.occludingOverlayFor(targetId) != null) return true
    if (targetId == "navigation.back") return false
    if (activeMenuVisible) {
        val isMenuItem = targetId.startsWith("menu.item.") ||
            targetId.startsWith("player.menu.") ||
            targetId.startsWith("library.playlist.track.more.")
        if (!isMenuItem) return true
    }
    val topLocalOverlay = registry.topLocalOverlay()
    if (topLocalOverlay != null && isTargetInsideLocalOverlay(targetId, topLocalOverlay)) {
        return false
    }
    if (playerExpanded) {
        val inPlayer = targetId == "player" || targetId.startsWith("player.")
        if (!inPlayer) return true
        if (!isWideLayout) {
            if (nowPlayingSubView != NowPlayingSubView.CONTROLS &&
                (targetId == "player.controls" || targetId == "player.more")
            ) {
                return true
            }
            if (nowPlayingSubView == NowPlayingSubView.LYRICS &&
                !lyricsControlsShown &&
                targetId in PLAYER_AUTO_HIDING_CONTROLS
            ) {
                return true
            }
        }
        return false
    }
    return when (modalOverlay) {
        AppShellModalOverlay.LICENSES -> !(targetId == "settings.licenses" || targetId.startsWith("settings.licenses."))
        AppShellModalOverlay.DOWNLOADS -> !(targetId == "library.downloads" || targetId.startsWith("library.downloads."))
        AppShellModalOverlay.SETTINGS -> !(
            targetId == "settings" ||
                targetId.startsWith("settings.") ||
                targetId == "servers" ||
                targetId.startsWith("servers.") ||
                targetId.startsWith("hifi_dsp.")
            )
        AppShellModalOverlay.SERVERS -> !(targetId == "servers" || targetId.startsWith("servers."))
        AppShellModalOverlay.NONE -> isOccludedByAlbumZoomOverlay(targetId, activeAlbumZoomPage)
    }
}

private fun isOccludedByAlbumZoomOverlay(
    targetId: String,
    activeAlbumZoomPage: String?,
): Boolean {
    if (activeAlbumZoomPage == null) return false
    if (targetId.startsWith("tab.") || targetId.startsWith("mini_player.")) return false
    return when (activeAlbumZoomPage) {
        "library.album.detail" -> !(
            targetId == "library.album.detail" ||
                targetId.startsWith("library.album.detail.") ||
                targetId == "album.detail" ||
                targetId.startsWith("album.detail.")
            )
        "library.podcast.detail" -> !(
            targetId == "library.podcast.detail" ||
                targetId.startsWith("library.podcast.detail.") ||
                targetId == "podcast.detail" ||
                targetId.startsWith("podcast.detail.")
            )
        else -> false
    }
}

private fun isTargetInsideLocalOverlay(
    targetId: String,
    overlay: RegisteredLocalOverlay,
): Boolean = targetId == overlay.overlayId ||
    targetId.startsWith("${overlay.overlayId}.") ||
    overlay.allowedTargetPrefixes.any { prefix ->
        if (prefix.endsWith(".") || prefix.endsWith("_")) targetId.startsWith(prefix)
        else targetId == prefix || targetId.startsWith("$prefix.")
    }

internal fun mapContextMenuItemToTargetId(actionId: String, owner: String?): String {
    val cleanOwner = owner?.trim().orEmpty()
    val cleanAction = actionId.trim().lowercase(Locale.ROOT)
    if (cleanOwner.startsWith("playlist_track_menu_") || cleanOwner.startsWith("track_")) {
        val suffix = PLAYLIST_MENU_REVERSE_MAP[cleanAction] ?: cleanAction
        return "library.playlist.track.more.$suffix"
    }
    if (cleanOwner.startsWith("now_playing_") || cleanOwner.startsWith("player_") || cleanOwner.startsWith("lyrics_")) {
        val suffix = PLAYER_MENU_REVERSE_MAP[cleanAction] ?: cleanAction
        return "player.menu.$suffix"
    }
    return "menu.item.$actionId"
}

internal fun resolveHostMenuActionIdForTarget(targetId: String): String? {
    val clean = targetId.trim()
    return when {
        clean.startsWith("library.playlist.track.more.") ->
            mapMenuActionIdForHost(clean.removePrefix("library.playlist.track.more."))
        clean.startsWith("player.menu.") ->
            mapMenuActionIdForHost(clean.removePrefix("player.menu."))
        clean.startsWith("menu.item.") ->
            clean.removePrefix("menu.item.")
        else -> null
    }
}

private val PLAYLIST_MENU_REVERSE_MAP: Map<String, String> = mapOf(
    "add_to_library" to "cache",
    "go_to_album" to "goto_album",
    "go_to_artist" to "goto_artist",
    "rate_song" to "rating",
)

private val PLAYER_MENU_REVERSE_MAP: Map<String, String> = mapOf(
    "add_to_library" to "cache",
    "go_to_album" to "goto_album",
    "go_to_artist" to "goto_artist",
)
