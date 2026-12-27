package com.amplayer.navidrome.automation.ui

import androidx.compose.foundation.gestures.scrollBy
import com.amplayer.navidrome.core.automation.navigation.UiExecutionMode
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiRectDp
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.data.ArtistPageStyle
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Extended semantic action handlers for context menus, modal dismiss (`scrim`|`back`|`button`),
 * idempotent `set_option`, player seek (`0.0..1.0` or `positionMs`), search submit, and
 * directional container scroll.
 */
internal object AppUiAutomationActionHandlers {

    private const val STATE_UPDATE_TIMEOUT_MS: Long = 1_500L
    private const val DEFAULT_SCROLL_DP: Float = 320f

    fun handleMenuAction(
        bindings: AppShellAutomationBindings?,
        targetId: String,
        normalizedAction: String,
        density: Float,
    ): UiActionExecutionOutcome {
        if (bindings == null) {
            return UiActionExecutionOutcome(
                ok = false, errorCode = UiNavErrorCodes.BRIDGE_UNAVAILABLE, message = "UI shell is not attached",
            )
        }
        val menuState = resolveActiveContextMenu(bindings)
        if (menuState == null || !menuState.isSettledOpen) {
            return UiActionExecutionOutcome(
                ok = false, errorCode = UiNavErrorCodes.TARGET_NOT_FOUND, message = "Context menu is not open",
            )
        }
        val owner = menuState.activeAnchorId
        if (normalizedAction == UiNavActions.DISMISS) {
            menuState.dismiss()
            return UiActionExecutionOutcome(
                ok = true, actionExecuted = true, menuOwner = owner, mutationCommitted = false,
            )
        }
        val hostActionId = resolveHostMenuActionIdForTarget(targetId)
            ?: return UiActionExecutionOutcome(
                ok = false, errorCode = UiNavErrorCodes.TARGET_NOT_FOUND, message = "Unknown menu target '$targetId'",
            )
        if (normalizedAction == "read") {
            val item = menuState.visibleMenuItems.firstOrNull { it.id == hostActionId }
                ?: return UiActionExecutionOutcome(
                    ok = false, errorCode = UiNavErrorCodes.TARGET_NOT_FOUND,
                    message = "Menu item '$hostActionId' not found in open menu",
                )
            return UiActionExecutionOutcome(
                ok = true, actionExecuted = true, visible = true, enabled = item.enabled,
                boundsDp = item.boundsPx?.toUiRectDp(density), menuOwner = owner, mutationCommitted = false,
            )
        }
        val invoked = menuState.invokeActionById(hostActionId)
        val targetKind = if (invoked && hostActionId == MENU_ACTION_ID_DOWNLOAD) "offline_download" else null
        return UiActionExecutionOutcome(
            ok = invoked, actionExecuted = invoked, menuOwner = owner, mutationCommitted = invoked,
            committedTargetKind = targetKind,
            errorCode = if (invoked) null else UiNavErrorCodes.TARGET_NOT_FOUND,
            message = if (invoked) null else "Menu item '$hostActionId' not found in open menu",
        )
    }

    fun handleDismissAction(
        bindings: AppShellAutomationBindings?,
        registry: UiAutomationRegistry,
        targetId: String,
        params: Map<String, String>,
    ): UiActionExecutionOutcome {
        val mode = params["mode"]?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: "back"
        if (mode !in setOf("scrim", "back", "button")) {
            return UiActionExecutionOutcome(
                ok = false, errorCode = UiNavErrorCodes.INVALID_ARGUMENT,
                message = "Unsupported dismiss mode '$mode'; expected scrim, back, or button",
            )
        }
        val activeMenu = bindings?.let(::resolveActiveContextMenu)
        if (activeMenu != null && (activeMenu.isVisible || activeMenu.isSettledOpen) &&
            (targetId == "context_menu" || targetId.startsWith("player.menu") || targetId.startsWith("library.playlist.track.more"))
        ) {
            activeMenu.dismiss()
            return UiActionExecutionOutcome(ok = true, actionExecuted = true, value = mode, mutationCommitted = false)
        }
        if (mode == "button") {
            val closeTargetIds = listOf(
                "$targetId.close",
                "$targetId.done",
                targetId.replace(".controls_sheet", ".controls_close"),
                targetId.replace(".sheet", ".done"),
            ).distinct()
            val closeBtn = closeTargetIds.firstNotNullOfOrNull { id ->
                registry.findTargetsById(id).firstOrNull { it.onClick != null }
            }
            if (closeBtn?.onClick != null) {
                closeBtn.onClick.invoke()
                return UiActionExecutionOutcome(ok = true, actionExecuted = true, value = mode, mutationCommitted = false)
            }
        }
        val matchingOverlay = registry.topLocalOverlay()?.takeIf { top ->
            targetId.isBlank() || top.overlayId == targetId || targetId.startsWith("${top.overlayId}.") || top.overlayId.startsWith(targetId)
        } ?: registry.topLocalOverlay()
        if (matchingOverlay != null) {
            matchingOverlay.onBack.invoke()
            return UiActionExecutionOutcome(ok = true, actionExecuted = true, value = mode, mutationCommitted = false)
        }
        if (bindings != null && bindings.navState.isModalOpen) {
            bindings.navState.closeModal()
            return UiActionExecutionOutcome(ok = true, actionExecuted = true, value = mode, mutationCommitted = false)
        }
        return UiActionExecutionOutcome(
            ok = false, errorCode = UiNavErrorCodes.TARGET_NOT_FOUND,
            message = "No active overlay matching '$targetId' to dismiss",
        )
    }

    suspend fun handleSetOptionAction(
        bindings: AppShellAutomationBindings?,
        registry: UiAutomationRegistry,
        target: RegisteredUiTarget?,
        normalizedId: String,
        params: Map<String, String>,
        visible: Boolean,
        boundsDp: UiRectDp?,
    ): UiActionExecutionOutcome {
        val rawOption = (params["option"] ?: params["value"] ?: params["tabId"])
            ?.trim()?.takeIf { it.isNotEmpty() }
            ?: return UiActionExecutionOutcome(
                ok = false, visible = visible, boundsDp = boundsDp,
                errorCode = UiNavErrorCodes.INVALID_ARGUMENT,
                message = "Action 'set_option' on '$normalizedId' requires 'option' or 'value'",
            )

        if (normalizedId == "settings.personalization.artist_page_style") {
            if (bindings == null) {
                return UiActionExecutionOutcome(
                    ok = false, errorCode = UiNavErrorCodes.BRIDGE_UNAVAILABLE, message = "UI shell is not attached",
                )
            }
            val desired = parseArtistPageStyle(rawOption)
                ?: return UiActionExecutionOutcome(
                    ok = false, visible = visible, boundsDp = boundsDp,
                    errorCode = UiNavErrorCodes.INVALID_ARGUMENT,
                    message = "Unsupported artist_page_style '$rawOption'; expected ios26 or ios27",
                )
            val current = bindings.uiSettingsViewModel.artistPageStyle.value
            if (current == desired) {
                return UiActionExecutionOutcome(
                    ok = true, actionExecuted = false, executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
                    visible = visible, enabled = true, value = current.wireKey, boundsDp = boundsDp,
                    mutationCommitted = false,
                )
            }
            bindings.uiSettingsViewModel.setArtistPageStyle(desired)
            val settledStyle = withTimeoutOrNull(STATE_UPDATE_TIMEOUT_MS) {
                bindings.uiSettingsViewModel.artistPageStyle.first { it == desired }
            } ?: bindings.uiSettingsViewModel.artistPageStyle.value
            return UiActionExecutionOutcome(
                ok = settledStyle == desired,
                actionExecuted = true,
                executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
                visible = visible,
                enabled = true,
                value = settledStyle.wireKey,
                boundsDp = boundsDp,
                mutationCommitted = settledStyle == desired,
                errorCode = if (settledStyle == desired) null else UiNavErrorCodes.TIMEOUT,
                message = if (settledStyle == desired) null else "Timed out waiting for artist_page_style=$rawOption",
            )
        }

        if (normalizedId == SettingsAutomationContributor.TARGET_ENCRYPTED_SEGMENT_CACHE_QUOTA) {
            return StorageAutomationActionHandlers.handleEncryptedSegmentCacheQuotaOption(bindings, rawOption, visible, boundsDp)
        }

        if (normalizedId == SettingsAutomationContributor.TARGET_DSD_MODE) {
            if (bindings == null) {
                return UiActionExecutionOutcome(
                    ok = false, errorCode = UiNavErrorCodes.BRIDGE_UNAVAILABLE, message = "UI shell is not attached",
                )
            }
            val desired = DsdOutputMode.fromWireOrLegacy(rawOption)
                ?: return UiActionExecutionOutcome(
                    ok = false, visible = visible, boundsDp = boundsDp,
                    errorCode = UiNavErrorCodes.INVALID_ARGUMENT,
                    message = "Unsupported dsd_mode '$rawOption'; expected auto, prefer_native_dsd, prefer_dop, or always_pcm",
                )
            val current = bindings.uiSettingsViewModel.playbackSettings.value.dsdOutputMode
            if (current == desired) {
                return UiActionExecutionOutcome(
                    ok = true, actionExecuted = false, executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
                    visible = visible, enabled = true, value = current.wireKey, boundsDp = boundsDp,
                    mutationCommitted = false,
                )
            }
            bindings.uiSettingsViewModel.updateDsdOutputMode(desired)
            val settled = withTimeoutOrNull(STATE_UPDATE_TIMEOUT_MS) {
                bindings.uiSettingsViewModel.playbackSettings.first { it.dsdOutputMode == desired }.dsdOutputMode
            } ?: bindings.uiSettingsViewModel.playbackSettings.value.dsdOutputMode
            return UiActionExecutionOutcome(
                ok = settled == desired,
                actionExecuted = true,
                executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
                visible = visible,
                enabled = true,
                value = settled.wireKey,
                boundsDp = boundsDp,
                mutationCommitted = settled == desired,
                errorCode = if (settled == desired) null else UiNavErrorCodes.TIMEOUT,
                message = if (settled == desired) null else "Timed out waiting for dsd_mode=$rawOption",
            )
        }

        if (normalizedId == "settings.appearance.theme_mode") {
            if (bindings == null) {
                return UiActionExecutionOutcome(
                    ok = false, errorCode = UiNavErrorCodes.BRIDGE_UNAVAILABLE, message = "UI shell is not attached",
                )
            }
            val desired = parseThemeMode(rawOption)
                ?: return UiActionExecutionOutcome(
                    ok = false, visible = visible, boundsDp = boundsDp,
                    errorCode = UiNavErrorCodes.INVALID_ARGUMENT,
                    message = "Unsupported theme_mode '$rawOption'; expected system, light, dark, or oled_black",
                )
            val current = bindings.uiSettingsViewModel.themeMode.value
            if (current == desired) {
                return UiActionExecutionOutcome(
                    ok = true, actionExecuted = false, visible = visible, enabled = true,
                    value = current.name.lowercase(Locale.ROOT), boundsDp = boundsDp, mutationCommitted = false,
                )
            }
            bindings.uiSettingsViewModel.setThemeMode(desired)
            val settledMode = withTimeoutOrNull(STATE_UPDATE_TIMEOUT_MS) {
                bindings.uiSettingsViewModel.themeMode.first { it == desired }
            } ?: bindings.uiSettingsViewModel.themeMode.value
            return UiActionExecutionOutcome(
                ok = settledMode == desired, actionExecuted = true, visible = visible, enabled = true,
                value = settledMode.name.lowercase(Locale.ROOT), boundsDp = boundsDp,
                mutationCommitted = settledMode == desired,
            )
        }

        val candidates = registry.findTargetsById(normalizedId)
        val matched = candidates.firstOrNull { t ->
            t.dataId.equals(rawOption, ignoreCase = true) ||
                t.entryId.equals(rawOption, ignoreCase = true) ||
                t.label.equals(rawOption, ignoreCase = true) ||
                t.value.equals(rawOption, ignoreCase = true)
        } ?: target
        if (matched == null) {
            return UiActionExecutionOutcome(
                ok = false, errorCode = UiNavErrorCodes.TARGET_NOT_FOUND,
                message = "Option '$rawOption' not found for '$normalizedId'",
            )
        }
        if (matched.selected == true || matched.value?.equals(rawOption, ignoreCase = true) == true) {
            return UiActionExecutionOutcome(
                ok = true, actionExecuted = false, visible = visible, enabled = matched.enabled,
                selected = matched.selected, value = matched.value ?: rawOption,
                boundsDp = matched.boundsPx?.toUiRectDp(bindings?.densityProvider() ?: 1f) ?: boundsDp,
                mutationCommitted = false,
            )
        }
        val click = matched.onClick ?: return UiActionExecutionOutcome(
            ok = false, visible = visible, boundsDp = boundsDp,
            errorCode = UiNavErrorCodes.UNSUPPORTED_ACTION,
            message = "Target '$normalizedId' option '$rawOption' is not clickable",
        )
        click.invoke()
        return UiActionExecutionOutcome(
            ok = true, actionExecuted = true, visible = visible, enabled = matched.enabled,
            selected = true, value = rawOption,
            boundsDp = matched.boundsPx?.toUiRectDp(bindings?.densityProvider() ?: 1f) ?: boundsDp,
            mutationCommitted = true,
        )
    }

    fun handlePlayerSeekAction(
        bindings: AppShellAutomationBindings?,
        playbackController: PlaybackController,
        registry: UiAutomationRegistry,
        normalizedId: String,
        params: Map<String, String>,
    ): UiActionExecutionOutcome {
        if (bindings == null) {
            return UiActionExecutionOutcome(
                ok = false, errorCode = UiNavErrorCodes.BRIDGE_UNAVAILABLE, message = "UI shell is not attached",
            )
        }
        return executePlayerSeek(
            isPlayerExpanded = bindings.playerSheetState.isExpanded,
            density = bindings.densityProvider(),
            playbackController = playbackController,
            registry = registry,
            normalizedId = normalizedId,
            params = params,
        )
    }

    internal fun executePlayerSeek(
        isPlayerExpanded: Boolean,
        density: Float,
        playbackController: PlaybackController,
        registry: UiAutomationRegistry,
        normalizedId: String,
        params: Map<String, String>,
    ): UiActionExecutionOutcome {
        if (!isPlayerExpanded) {
            return UiActionExecutionOutcome(
                ok = false, errorCode = UiNavErrorCodes.TARGET_NOT_FOUND,
                message = "Full-screen player must be expanded to seek '$normalizedId'",
            )
        }
        val state = playbackController.playbackState.value
        val durationMs = state.durationMs.coerceAtLeast(0L)
        if (state.currentSong == null) {
            return UiActionExecutionOutcome(
                ok = false, errorCode = UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE,
                message = "No active track to seek",
            )
        }
        val rawPosMs = params["positionMs"]?.trim()?.takeIf { it.isNotEmpty() }
        val rawVal = params["value"]?.trim()?.takeIf { it.isNotEmpty() }
        val targetMs: Long = when {
            rawPosMs != null -> {
                val parsed = rawPosMs.toLongOrNull()
                    ?: return UiActionExecutionOutcome(
                        ok = false, errorCode = UiNavErrorCodes.INVALID_ARGUMENT,
                        message = "Invalid positionMs '$rawPosMs'",
                    )
                if (parsed < 0L) {
                    return UiActionExecutionOutcome(
                        ok = false, errorCode = UiNavErrorCodes.INVALID_ARGUMENT,
                        message = "positionMs must be >= 0",
                    )
                }
                if (durationMs > 0L) parsed.coerceIn(0L, durationMs) else parsed
            }
            rawVal != null -> {
                val frac = rawVal.toDoubleOrNull()?.takeIf { it.isFinite() }
                    ?: return UiActionExecutionOutcome(
                        ok = false, errorCode = UiNavErrorCodes.INVALID_ARGUMENT,
                        message = "Invalid slider value '$rawVal'",
                    )
                if (frac < 0.0 || frac > 1.0) {
                    return UiActionExecutionOutcome(
                        ok = false, errorCode = UiNavErrorCodes.INVALID_ARGUMENT,
                        message = "Slider value $frac is outside allowed range [0.0, 1.0]",
                    )
                }
                (durationMs * frac).toLong().coerceIn(0L, durationMs)
            }
            else -> return UiActionExecutionOutcome(
                ok = false, errorCode = UiNavErrorCodes.INVALID_ARGUMENT,
                message = "Action 'set_slider' on '$normalizedId' requires 'value' (0.0..1.0) or 'positionMs'",
            )
        }
        val seekTarget = registry.findTargetsById("player.seek_bar").firstOrNull()
        val boundsDp = seekTarget?.boundsPx?.toUiRectDp(density)
        playbackController.seekTo(targetMs)
        return UiActionExecutionOutcome(
            ok = true, actionExecuted = true, executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
            visible = true, enabled = true, value = targetMs.toString(),
            boundsDp = boundsDp, mutationCommitted = true,
        )
    }

    fun handleSearchInputAction(
        bindings: AppShellAutomationBindings,
        normalizedAction: String,
        params: Map<String, String>,
    ): UiActionExecutionOutcome = when (normalizedAction) {
        "read" -> UiActionExecutionOutcome(
            ok = true, actionExecuted = true, visible = true, enabled = true,
            value = bindings.libraryBrowseViewModel.searchQuery.value, mutationCommitted = false,
        )
        "clear" -> {
            bindings.libraryBrowseViewModel.updateSearchQuery("")
            UiActionExecutionOutcome(ok = true, actionExecuted = true, value = "", mutationCommitted = true)
        }
        UiNavActions.SUBMIT -> {
            val text = params["text"] ?: params["query"] ?: params["value"]
            bindings.navState.activateSearchInput()
            if (text != null) {
                bindings.libraryBrowseViewModel.updateSearchQuery(text)
            }
            bindings.libraryBrowseViewModel.refreshSearch()
            UiActionExecutionOutcome(
                ok = true, actionExecuted = true, visible = true, enabled = true,
                value = bindings.libraryBrowseViewModel.searchQuery.value, mutationCommitted = true,
            )
        }
        else -> {
            val text = params["text"] ?: params["query"] ?: params["value"] ?: ""
            val shouldSubmit = params["submit"]?.trim()?.equals("true", ignoreCase = true) == true
            bindings.navState.activateSearchInput()
            bindings.libraryBrowseViewModel.updateSearchQuery(text)
            if (shouldSubmit) {
                bindings.libraryBrowseViewModel.refreshSearch()
            }
            UiActionExecutionOutcome(
                ok = true, actionExecuted = true, visible = true, enabled = true,
                value = text, mutationCommitted = true,
            )
        }
    }

    suspend fun handleDirectionalScroll(
        bindings: AppShellAutomationBindings,
        container: RegisteredScrollContainer,
        normalizedAction: String,
        params: Map<String, String>,
    ): Boolean {
        val density = bindings.densityProvider()
        val direction = params["direction"]?.trim()?.lowercase(Locale.ROOT)
        val distanceDp = params["distanceDp"]?.trim()?.toFloatOrNull()
        val rawDeltaPx = when {
            direction != null -> {
                val magnitudePx = (distanceDp ?: DEFAULT_SCROLL_DP).coerceAtLeast(1f) * density
                when (direction) {
                    "up", "left" -> -magnitudePx
                    "down", "right" -> magnitudePx
                    else -> magnitudePx
                }
            }
            params["deltaDp"] != null -> (params["deltaDp"]?.trim()?.toFloatOrNull() ?: 0f) * density
            normalizedAction == "paginate" -> {
                val viewport = bindings.viewportHeightPxProvider()
                if (viewport > 0f) viewport * 0.8f else DEFAULT_SCROLL_DP * density
            }
            else -> (params["offsetDp"]?.trim()?.toFloatOrNull() ?: DEFAULT_SCROLL_DP) * density
        }
        return when {
            container.listState != null -> { container.listState.scrollBy(rawDeltaPx); true }
            container.gridState != null -> { container.gridState.scrollBy(rawDeltaPx); true }
            container.scrollState != null -> { container.scrollState.scrollBy(rawDeltaPx); true }
            else -> false
        }
    }

    private fun parseArtistPageStyle(raw: String): ArtistPageStyle? = when (raw.lowercase(Locale.ROOT)) {
        "ios26", "ios_26" -> ArtistPageStyle.IOS_26
        "ios27", "ios_27" -> ArtistPageStyle.IOS_27
        else -> null
    }

    private fun parseThemeMode(raw: String): AmThemeMode? = when (raw.lowercase(Locale.ROOT)) {
        "system", "auto" -> AmThemeMode.SYSTEM
        "light" -> AmThemeMode.LIGHT
        "dark" -> AmThemeMode.DARK
        "oled", "oled_black", "black" -> AmThemeMode.OLED_BLACK
        else -> null
    }
}
