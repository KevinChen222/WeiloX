package com.amplayer.navidrome.automation.ui

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.platform.AndroidUiDispatcher
import com.amplayer.navidrome.core.automation.navigation.UiCandidateItem
import com.amplayer.navidrome.core.automation.navigation.UiExecutionMode
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.navigation.UiRectDp
import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import java.util.Locale
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class AppUiAutomationActionExecutor(
    private val registry: UiAutomationRegistry,
    private val targetRegistry: TargetRegistry,
    private val stepExecutor: AppUiAutomationStepExecutor,
    private val scrollExecutor: AppUiAutomationScrollExecutor,
    private val uiDispatcher: CoroutineContext = AndroidUiDispatcher.Main,
) {
    suspend fun executeAction(
        targetId: String,
        action: String,
        params: Map<String, String>,
    ): UiActionExecutionOutcome = withContext(uiDispatcher) {
        val bindings = registry.bindings
        val normalizedId = targetId.trim()
        val normalizedAction = action.trim().lowercase(Locale.ROOT)
        val density = bindings?.densityProvider() ?: 1f
        val viewportHeight = bindings?.viewportHeightPxProvider() ?: 0f

        if (normalizedId == "navigation.back" || normalizedAction == UiNavActions.BACK) {
            val res = stepExecutor.executeStep(UiNavStepSpec(1, UiNavigationPlanner.STEP_NAVIGATE_BACK, "", ""))
            return@withContext UiActionExecutionOutcome(
                ok = res.ok, actionExecuted = res.ok, executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
                errorCode = res.errorCode, message = res.message,
            )
        }
        if (normalizedId == "library.playlist.track.more.cache") {
            return@withContext handleTrackCacheMenuAction(bindings, normalizedAction, density)
        }
        if (normalizedId == "search.input" && bindings != null && normalizedAction in SEARCH_INPUT_ACTIONS) {
            return@withContext handleSearchInputAction(bindings, normalizedAction, params)
        }

        val matches = filterRegisteredTargets(registry.findTargetsById(normalizedId), params)
        if (matches.size > 1) {
            val candidates = matches.mapIndexed { idx, t ->
                UiCandidateItem(t.entryId, t.occurrence ?: (idx + 1), t.label ?: t.dataId ?: t.targetId, index = idx)
            }
            return@withContext UiActionExecutionOutcome(
                ok = false, candidates = candidates, errorCode = UiNavErrorCodes.AMBIGUOUS_TARGET,
                message = "Multiple targets match '$normalizedId'",
            )
        }

        val target = matches.firstOrNull()
        if (target == null) {
            if (normalizedAction in SCROLL_FAMILY_ACTIONS && bindings != null) {
                return@withContext handleScrollAction(bindings, normalizedId, normalizedAction, params)
            }
            return@withContext if (bindings == null) {
                fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "UI shell is not attached")
            } else {
                fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Target '$normalizedId' is not visible or registered")
            }
        }

        val rect = target.boundsPx
        val visible = rect != null && !rect.isEmpty &&
            (viewportHeight <= 0f || (rect.bottom > 0f && rect.top < viewportHeight))
        val boundsDp = rect?.toUiRectDp(density)

        if (normalizedAction == ACTION_READ) {
            return@withContext targetOutcome(target, visible, boundsDp, ok = true, executed = true, mutated = false)
        }
        val occludingOverlay = registry.occludingOverlayFor(normalizedId)
        if (occludingOverlay != null) {
            return@withContext targetOutcome(
                target, visible, boundsDp, ok = false, executed = false, mutated = false,
                errorCode = UiNavErrorCodes.STEP_FAILED,
                message = "Target '$normalizedId' is occluded by overlay '${occludingOverlay.overlayId}'",
            )
        }
        if (normalizedAction == ACTION_LOCATE) {
            return@withContext if (bindings != null && !visible) {
                handleScrollAction(bindings, normalizedId, normalizedAction, params)
            } else {
                targetOutcome(target, visible, boundsDp, ok = true, executed = true, mutated = false)
            }
        }
        if (normalizedAction == UiNavActions.SCROLL || normalizedAction == ACTION_PAGINATE) {
            return@withContext if (bindings != null) {
                handleScrollAction(bindings, normalizedId, normalizedAction, params)
            } else {
                fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "UI shell is not attached")
            }
        }
        if (!target.enabled) {
            return@withContext targetOutcome(
                target, visible, boundsDp, ok = false, executed = false, mutated = false,
                errorCode = UiNavErrorCodes.STEP_FAILED, message = "Target '$normalizedId' is disabled",
            )
        }
        executeTargetAction(bindings, target, normalizedId, normalizedAction, params, visible, boundsDp)
    }

    private suspend fun executeTargetAction(
        bindings: AppShellAutomationBindings?,
        target: RegisteredUiTarget,
        normalizedId: String,
        normalizedAction: String,
        params: Map<String, String>,
        visible: Boolean,
        boundsDp: UiRectDp?,
    ): UiActionExecutionOutcome = when (normalizedAction) {
        ACTION_ENABLE -> executeSwitchAction(target, normalizedId, desired = true, visible = visible, boundsDp = boundsDp)
        ACTION_DISABLE -> executeSwitchAction(target, normalizedId, desired = false, visible = visible, boundsDp = boundsDp)
        ACTION_TOGGLE -> executeSwitchAction(target, normalizedId, desired = null, visible = visible, boundsDp = boundsDp)
        ACTION_SET, UiNavActions.SET_SLIDER -> executeSliderAction(target, normalizedId, normalizedAction, params, visible, boundsDp)
        UiNavActions.INPUT_TEXT -> executeTextAction(
            target, normalizedId, normalizedAction, params["text"] ?: params["value"] ?: params["query"] ?: "", visible, boundsDp,
        )
        ACTION_CLEAR -> executeTextAction(target, normalizedId, normalizedAction, "", visible, boundsDp)
        UiNavActions.CLICK, ACTION_OPEN, ACTION_CONFIRM, ACTION_CANCEL -> {
            val cb = target.onClick ?: return unsupported(normalizedId, normalizedAction, target, visible, boundsDp)
            val previousStyle = if (normalizedId == TARGET_ARTIST_PAGE_STYLE) {
                bindings?.uiSettingsViewModel?.artistPageStyle?.value
            } else {
                null
            }
            cb.invoke()
            val resolvedValueOverride = if (previousStyle != null && bindings != null) {
                val nextStyle = withTimeoutOrNull(STATE_UPDATE_TIMEOUT_MS) {
                    bindings.uiSettingsViewModel.artistPageStyle.first { it != previousStyle }
                } ?: bindings.uiSettingsViewModel.artistPageStyle.value
                nextStyle.wireKey
            } else {
                null
            }
            val updated = findCurrentTarget(normalizedId, target.token) ?: target
            targetOutcome(
                updated, visible, boundsDp, ok = true, executed = true, mutated = true,
                valueOverride = resolvedValueOverride ?: updated.value,
            )
        }
        UiNavActions.LONG_CLICK -> {
            val cb = target.onLongClick ?: return unsupported(normalizedId, normalizedAction, target, visible, boundsDp)
            cb.invoke()
            targetOutcome(target, visible, boundsDp, ok = true, executed = true, mutated = true)
        }
        else -> unsupported(normalizedId, normalizedAction, target, visible, boundsDp)
    }

    private fun executeTextAction(
        target: RegisteredUiTarget,
        normalizedId: String,
        normalizedAction: String,
        text: String,
        visible: Boolean,
        boundsDp: UiRectDp?,
    ): UiActionExecutionOutcome {
        val cb = target.onInputText ?: return unsupported(normalizedId, normalizedAction, target, visible, boundsDp)
        cb.invoke(text)
        val updated = findCurrentTarget(normalizedId, target.token) ?: target
        return targetOutcome(
            updated, visible, boundsDp, ok = true, executed = true, mutated = true,
            valueOverride = updated.value ?: text,
        )
    }

    private fun executeSwitchAction(
        target: RegisteredUiTarget,
        normalizedId: String,
        desired: Boolean?,
        visible: Boolean,
        boundsDp: UiRectDp?,
    ): UiActionExecutionOutcome {
        if (desired != null && target.checked == desired) {
            return targetOutcome(target, visible, boundsDp, ok = true, executed = false, mutated = false)
        }
        val actionLabel = when (desired) {
            true -> ACTION_ENABLE
            false -> ACTION_DISABLE
            null -> ACTION_TOGGLE
        }
        val cb = target.onClick ?: return unsupported(normalizedId, actionLabel, target, visible, boundsDp)
        cb.invoke()
        val updated = findCurrentTarget(normalizedId, target.token)
        val resolvedChecked = updated?.checked ?: desired ?: target.checked?.not()
        return targetOutcome(
            updated ?: target, visible, boundsDp, ok = true, executed = true, mutated = true,
            checkedOverride = resolvedChecked,
        )
    }

    private fun executeSliderAction(
        target: RegisteredUiTarget,
        normalizedId: String,
        normalizedAction: String,
        params: Map<String, String>,
        visible: Boolean,
        boundsDp: UiRectDp?,
    ): UiActionExecutionOutcome {
        val cb = target.onSetSlider ?: return unsupported(normalizedId, normalizedAction, target, visible, boundsDp)
        val descriptor = targetRegistry.findTarget(normalizedId)
        val (numericValue, matchedSpec) = resolveNumericSliderValue(params, descriptor?.params.orEmpty())
            ?: return targetOutcome(
                target, visible, boundsDp, ok = false, executed = false, mutated = false,
                errorCode = UiNavErrorCodes.INVALID_ARGUMENT,
                message = "Action '$normalizedAction' on '$normalizedId' requires a valid numeric value",
            )
        val min = matchedSpec?.min
        val max = matchedSpec?.max
        if ((min != null && numericValue < min) || (max != null && numericValue > max)) {
            return targetOutcome(
                target, visible, boundsDp, ok = false, executed = false, mutated = false,
                errorCode = UiNavErrorCodes.INVALID_ARGUMENT,
                message = "Value $numericValue for '$normalizedId' is outside allowed range [$min, $max]",
            )
        }
        val floatVal = numericValue.toFloat()
        cb.invoke(floatVal)
        val updated = findCurrentTarget(normalizedId, target.token) ?: target
        return targetOutcome(
            updated, visible, boundsDp, ok = true, executed = true, mutated = true,
            valueOverride = updated.value ?: floatVal.toString(),
        )
    }

    private fun resolveNumericSliderValue(
        params: Map<String, String>,
        specs: List<UiTargetParamSpec>,
    ): Pair<Double, UiTargetParamSpec?>? {
        val numericSpecs = specs.filter { it.type.trim().lowercase(Locale.ROOT) in NUMERIC_PARAM_TYPES }
        val boundedSpec = numericSpecs.firstOrNull { it.min != null || it.max != null }
        val keys = (listOf("value", "gain", "gainDb") + numericSpecs.map { it.name }).distinct()
        for (key in keys) {
            val raw = params[key]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val parsed = raw.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
            val spec = numericSpecs.firstOrNull { it.name == key } ?: boundedSpec
            return parsed to spec
        }
        return null
    }

    private fun handleTrackCacheMenuAction(
        bindings: AppShellAutomationBindings?,
        normalizedAction: String,
        density: Float,
    ): UiActionExecutionOutcome {
        if (bindings == null) return fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "UI shell is not attached")
        val menuState = resolveActiveContextMenu(bindings)
        if (menuState == null || !menuState.isSettledOpen) {
            return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Track context menu is not open")
        }
        val owner = menuState.activeAnchorId
        if (normalizedAction == ACTION_READ) {
            val item = menuState.visibleMenuItems.firstOrNull { it.id == MENU_ACTION_ID_DOWNLOAD }
                ?: return fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Cache action '$MENU_ACTION_ID_DOWNLOAD' not found in open menu")
            return UiActionExecutionOutcome(
                ok = true, actionExecuted = true, visible = true, enabled = item.enabled,
                boundsDp = item.boundsPx?.toUiRectDp(density), menuOwner = owner, mutationCommitted = false,
            )
        }
        val invoked = menuState.invokeActionById(MENU_ACTION_ID_DOWNLOAD)
        return UiActionExecutionOutcome(
            ok = invoked, actionExecuted = invoked, menuOwner = owner, mutationCommitted = invoked,
            committedTargetKind = if (invoked) "offline_download" else null,
            errorCode = if (invoked) null else UiNavErrorCodes.TARGET_NOT_FOUND,
            message = if (invoked) null else "Cache action '$MENU_ACTION_ID_DOWNLOAD' not found in open menu",
        )
    }

    private fun handleSearchInputAction(
        bindings: AppShellAutomationBindings,
        normalizedAction: String,
        params: Map<String, String>,
    ): UiActionExecutionOutcome = when (normalizedAction) {
        ACTION_READ -> UiActionExecutionOutcome(
            ok = true, actionExecuted = true, visible = true, enabled = true,
            value = bindings.libraryBrowseViewModel.searchQuery.value, mutationCommitted = false,
        )
        ACTION_CLEAR -> {
            bindings.libraryBrowseViewModel.updateSearchQuery("")
            UiActionExecutionOutcome(ok = true, actionExecuted = true, value = "", mutationCommitted = true)
        }
        else -> {
            val text = params["text"] ?: params["query"] ?: params["value"] ?: ""
            bindings.navState.activateSearchInput()
            bindings.libraryBrowseViewModel.updateSearchQuery(text)
            UiActionExecutionOutcome(ok = true, actionExecuted = true, value = text, mutationCommitted = true)
        }
    }

    private suspend fun handleScrollAction(
        bindings: AppShellAutomationBindings,
        normalizedId: String,
        normalizedAction: String,
        params: Map<String, String>,
    ): UiActionExecutionOutcome {
        val containerId = params["containerId"]?.trim()?.takeIf { it.isNotEmpty() } ?: normalizedId
        val container = registry.findScrollContainer(containerId)
            ?: registry.findScrollContainer(resolveHostPage(bindings).currentPage)
        if (container != null && (normalizedAction == UiNavActions.SCROLL || normalizedAction == ACTION_PAGINATE)) {
            val density = bindings.densityProvider()
            val deltaPx = when {
                params["deltaDp"] != null -> (params["deltaDp"]?.trim()?.toFloatOrNull() ?: 0f) * density
                normalizedAction == ACTION_PAGINATE -> {
                    val viewport = bindings.viewportHeightPxProvider()
                    if (viewport > 0f) viewport * 0.8f else DEFAULT_SCROLL_DP * density
                }
                else -> (params["offsetDp"]?.trim()?.toFloatOrNull() ?: DEFAULT_SCROLL_DP) * density
            }
            val scrolled = when {
                container.listState != null -> { container.listState.scrollBy(deltaPx); true }
                container.gridState != null -> { container.gridState.scrollBy(deltaPx); true }
                container.scrollState != null -> { container.scrollState.scrollBy(deltaPx); true }
                else -> false
            }
            if (scrolled) {
                return UiActionExecutionOutcome(ok = true, actionExecuted = true, visible = true, enabled = true)
            }
        }
        val stepRes = scrollExecutor.executeScrollToTarget(
            bindings = bindings,
            step = UiNavStepSpec(1, UiNavigationPlanner.STEP_SCROLL_TO_TARGET, "", normalizedId, normalizedId, params),
        )
        return UiActionExecutionOutcome(
            ok = stepRes.ok, actionExecuted = stepRes.ok, visible = stepRes.ok, enabled = stepRes.ok,
            boundsDp = stepRes.boundsDp, entryId = stepRes.entryId,
            errorCode = stepRes.errorCode, message = stepRes.message,
        )
    }

    private fun findCurrentTarget(targetId: String, token: Long): RegisteredUiTarget? =
        registry.findTargetsById(targetId).firstOrNull { it.token == token }

    private fun targetOutcome(
        target: RegisteredUiTarget,
        visible: Boolean,
        boundsDp: UiRectDp?,
        ok: Boolean,
        executed: Boolean,
        mutated: Boolean,
        checkedOverride: Boolean? = target.checked,
        valueOverride: String? = target.value,
        errorCode: String? = null,
        message: String? = null,
    ): UiActionExecutionOutcome = UiActionExecutionOutcome(
        ok = ok,
        actionExecuted = executed,
        executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
        visible = visible,
        enabled = target.enabled,
        checked = checkedOverride,
        selected = target.selected,
        value = valueOverride,
        boundsDp = boundsDp,
        entryId = target.entryId,
        mutationCommitted = mutated,
        errorCode = errorCode,
        message = message,
    )

    private fun unsupported(
        targetId: String,
        action: String,
        target: RegisteredUiTarget,
        visible: Boolean,
        boundsDp: UiRectDp?,
    ): UiActionExecutionOutcome = targetOutcome(
        target, visible, boundsDp, ok = false, executed = false, mutated = false,
        errorCode = UiNavErrorCodes.UNSUPPORTED_ACTION,
        message = "Action '$action' is not supported on '$targetId'",
    )

    private fun fail(errorCode: String, message: String): UiActionExecutionOutcome =
        UiActionExecutionOutcome(ok = false, errorCode = errorCode, message = message)

    private fun filterRegisteredTargets(
        all: List<RegisteredUiTarget>,
        params: Map<String, String>,
    ): List<RegisteredUiTarget> {
        if (all.size <= 1) return all
        val entryId = params["entryId"]?.trim()?.takeIf { it.isNotEmpty() }
        val dataId = (params["trackId"] ?: params["itemId"] ?: params["sectionId"] ?: params["tabId"])
            ?.trim()?.takeIf { it.isNotEmpty() }
        val occ = params["occurrence"]?.trim()?.toIntOrNull()
        var filtered = all
        if (entryId != null) filtered = filtered.filter { it.entryId == entryId }
        if (dataId != null && filtered.size > 1) filtered = filtered.filter { it.dataId == dataId }
        if (occ != null && filtered.size > 1) filtered = filtered.filter { it.occurrence == occ }
        return filtered
    }

    private companion object {
        const val ACTION_READ = "read"
        const val ACTION_ENABLE = "enable"
        const val ACTION_DISABLE = "disable"
        const val ACTION_TOGGLE = "toggle"
        const val ACTION_SET = "set"
        const val ACTION_CLEAR = "clear"
        const val ACTION_OPEN = "open"
        const val ACTION_CONFIRM = "confirm"
        const val ACTION_CANCEL = "cancel"
        const val ACTION_LOCATE = "locate"
        const val ACTION_PAGINATE = "paginate"
        const val DEFAULT_SCROLL_DP = 320f
        const val TARGET_ARTIST_PAGE_STYLE = "settings.personalization.artist_page_style"
        const val STATE_UPDATE_TIMEOUT_MS = 1_500L

        val SEARCH_INPUT_ACTIONS = setOf(ACTION_READ, UiNavActions.INPUT_TEXT, ACTION_CLEAR)
        val SCROLL_FAMILY_ACTIONS = setOf(ACTION_LOCATE, UiNavActions.SCROLL, ACTION_PAGINATE)
        val NUMERIC_PARAM_TYPES = setOf("float", "double", "number", "int", "integer")
    }
}
