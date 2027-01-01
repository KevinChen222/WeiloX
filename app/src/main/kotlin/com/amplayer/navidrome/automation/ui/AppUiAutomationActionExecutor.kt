package com.amplayer.navidrome.automation.ui

import androidx.compose.foundation.lazy.LazyListState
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
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import java.util.Locale
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class AppUiAutomationActionExecutor(
    private val registry: UiAutomationRegistry,
    private val targetRegistry: TargetRegistry,
    private val playbackController: PlaybackController,
    private val stepExecutor: AppUiAutomationStepExecutor,
    private val scrollExecutor: AppUiAutomationScrollExecutor,
    private val uiDispatcher: CoroutineContext = AndroidUiDispatcher.Main,
    private val serverSwitchBackingProvider: (() -> ServerSwitchBackingState?)? = null,
    private val serverSwitchScrollToItem: (suspend (LazyListState, Int) -> Unit)? = null,
    private val touchInjector: AppAutomationTouchInjector? = null,
    private val edgeBackInjectorProvider: (() -> AppAutomationEdgeBackInjector?)? = null,
) {
    suspend fun executeAction(
        targetId: String,
        action: String,
        params: Map<String, String>,
    ): UiActionExecutionOutcome = withContext(uiDispatcher) {
        val bindings = registry.bindings
        val rawId = targetId.trim()
        val normalizedAction = action.trim().lowercase(Locale.ROOT)
        val normalizedId = AppUiAutomationTargetPrepSupport.resolveEffectiveActionTargetId(
            registry = registry,
            bindings = bindings,
            requestedId = rawId,
            normalizedAction = normalizedAction,
            params = params,
        )
        val density = bindings?.densityProvider() ?: 1f
        val viewportHeight = bindings?.viewportHeightPxProvider() ?: 0f

        if (normalizedAction == UiNavActions.DRAG) {
            val injector = touchInjector
                ?: return@withContext fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "Synthetic touch injector is not bound")
            return@withContext injector.executeDrag(normalizedId, params)
        }
        if (normalizedAction == UiNavActions.EDGE_BACK) {
            val injector = edgeBackInjectorProvider?.invoke()
                ?: return@withContext fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "Synthetic edge-back injector is not bound")
            return@withContext injector.executeEdgeBack(normalizedId, params)
        }
        if (normalizedId == AppAutomationTouchInjector.TARGET_UI_VIEWPORT && normalizedAction == ACTION_READ) {
            if (bindings == null) return@withContext fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "UI shell is not attached")
            return@withContext UiActionExecutionOutcome(
                ok = true, actionExecuted = true, executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
                visible = true, enabled = true, value = resolveHostPage(bindings).currentPage, mutationCommitted = false,
            )
        }
        if (normalizedId == "navigation.back" || normalizedAction == UiNavActions.BACK) {
            val res = stepExecutor.executeStep(UiNavStepSpec(1, UiNavigationPlanner.STEP_NAVIGATE_BACK, "", ""))
            return@withContext UiActionExecutionOutcome(
                ok = res.ok, actionExecuted = res.ok, executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
                errorCode = res.errorCode, message = res.message,
            )
        }
        if (normalizedAction == UiNavActions.DISMISS) {
            return@withContext AppUiAutomationActionHandlers.handleDismissAction(bindings, registry, normalizedId, params)
        }
        if (resolveHostMenuActionIdForTarget(normalizedId) != null) {
            return@withContext AppUiAutomationActionHandlers.handleMenuAction(bindings, normalizedId, normalizedAction, density)
        }
        if (normalizedId == "search.input" && bindings != null && normalizedAction in SEARCH_INPUT_ACTIONS) {
            return@withContext AppUiAutomationActionHandlers.handleSearchInputAction(bindings, normalizedAction, params)
        }
        if ((normalizedId == "player.controls" || normalizedId == "player.seek_bar") &&
            (normalizedAction == UiNavActions.SET_SLIDER || normalizedAction == ACTION_SET)
        ) {
            return@withContext AppUiAutomationActionHandlers.handlePlayerSeekAction(
                bindings, playbackController, registry, normalizedId, params,
            )
        }
        if (normalizedId == SettingsAutomationContributor.TARGET_THEME_MODE && normalizedAction == ACTION_READ && bindings != null) {
            val registered = registry.findTargetsById(normalizedId).firstOrNull()
            val rect = registered?.boundsPx
            val vis = rect != null && !rect.isEmpty && (viewportHeight <= 0f || (rect.bottom > 0f && rect.top < viewportHeight))
            return@withContext UiActionExecutionOutcome(
                ok = true, actionExecuted = true, executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
                visible = vis, enabled = true, value = bindings.uiSettingsViewModel.themeMode.value.name.lowercase(Locale.ROOT),
                boundsDp = rect?.toUiRectDp(density), mutationCommitted = false,
            )
        }
        if (normalizedAction == UiNavActions.SET_OPTION) {
            var optionMatches = filterRegisteredTargets(registry.findTargetsById(normalizedId), params)
            val skipThemeAutoScroll = normalizedId == SettingsAutomationContributor.TARGET_THEME_MODE &&
                (bindings == null || resolveHostPage(bindings).currentPage != "settings.appearance")
            val effectiveOptionParams = if (skipThemeAutoScroll) {
                params
            } else {
                val optionPrep = AppUiAutomationDetailAndServerSupport.prepareTargetForAction(
                    registry = registry,
                    scrollExecutor = scrollExecutor,
                    bindings = bindings,
                    normalizedId = normalizedId,
                    normalizedAction = normalizedAction,
                    params = params,
                    currentMatches = optionMatches,
                    viewportHeight = viewportHeight,
                )
                if (optionPrep is AutoScrollActionPrep.ShortCircuit) return@withContext optionPrep.outcome
                (optionPrep as? AutoScrollActionPrep.Proceed)?.resolvedParams ?: params
            }
            optionMatches = filterRegisteredTargets(registry.findTargetsById(normalizedId), effectiveOptionParams)
            val registered = optionMatches.firstOrNull()
            val rect = registered?.boundsPx
            val vis = rect != null && !rect.isEmpty &&
                (viewportHeight <= 0f || (rect.bottom > 0f && rect.top < viewportHeight))
            val outcome = AppUiAutomationActionHandlers.handleSetOptionAction(
                bindings, registry, registered, normalizedId, effectiveOptionParams, vis, rect?.toUiRectDp(density),
            )
            if (normalizedId == SettingsAutomationContributor.TARGET_THEME_MODE && outcome.mutationCommitted) {
                registry.bumpRevision()
            }
            return@withContext outcome
        }

        var matches = filterRegisteredTargets(registry.findTargetsById(normalizedId), params)
        val prep = AppUiAutomationDetailAndServerSupport.prepareTargetForAction(
            registry = registry,
            scrollExecutor = scrollExecutor,
            bindings = bindings,
            normalizedId = normalizedId,
            normalizedAction = normalizedAction,
            params = params,
            currentMatches = matches,
            viewportHeight = viewportHeight,
            serverSwitchBacking = serverSwitchBackingProvider?.invoke(),
            serverSwitchScrollToItem = serverSwitchScrollToItem,
        )
        if (prep is AutoScrollActionPrep.ShortCircuit) return@withContext prep.outcome
        val effectiveParams = (prep as? AutoScrollActionPrep.Proceed)?.resolvedParams ?: params
        val postPrepId = AppUiAutomationTargetPrepSupport.resolveAliasTargetId(registry, bindings, normalizedId)
        matches = filterRegisteredTargets(registry.findTargetsById(postPrepId), effectiveParams)
        if (matches.size > 1) {
            val candidates = matches.mapIndexed { idx, t ->
                UiCandidateItem(t.entryId, t.occurrence ?: (idx + 1), t.label ?: t.dataId ?: t.targetId, index = idx)
            }
            return@withContext UiActionExecutionOutcome(
                ok = false, candidates = candidates, errorCode = UiNavErrorCodes.AMBIGUOUS_TARGET,
                message = "Multiple targets match '$postPrepId'",
            )
        }

        val target = matches.firstOrNull()
        if (target == null) {
            if (normalizedAction in SCROLL_FAMILY_ACTIONS && bindings != null) {
                return@withContext handleScrollAction(bindings, postPrepId, normalizedAction, params)
            }
            return@withContext if (bindings == null) {
                fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "UI shell is not attached")
            } else {
                fail(UiNavErrorCodes.TARGET_NOT_FOUND, "Target '$postPrepId' is not visible or registered")
            }
        }

        val rect = target.boundsPx
        val visible = rect != null && !rect.isEmpty &&
            (viewportHeight <= 0f || (rect.bottom > 0f && rect.top < viewportHeight))
        val boundsDp = rect?.toUiRectDp(density)

        if (normalizedAction == ACTION_READ) {
            return@withContext targetOutcome(target, visible, boundsDp, ok = true, executed = true, mutated = false)
        }
        val occludingOverlay = registry.occludingOverlayFor(postPrepId)
        if (occludingOverlay != null || (bindings != null && isTargetOccludedByOverlay(postPrepId, bindings, registry))) {
            val overlayName = occludingOverlay?.overlayId
                ?: bindings?.let { resolveActiveOverlayId(it, registry) }
                ?: "modal_overlay"
            return@withContext targetOutcome(
                target, visible, boundsDp, ok = false, executed = false, mutated = false,
                errorCode = UiNavErrorCodes.STEP_FAILED,
                message = "Target '$postPrepId' is occluded by overlay '$overlayName'",
            )
        }
        if (normalizedAction == ACTION_LOCATE) {
            return@withContext if (bindings != null && !visible) {
                handleScrollAction(bindings, postPrepId, normalizedAction, params)
            } else {
                targetOutcome(target, visible, boundsDp, ok = true, executed = true, mutated = false)
            }
        }
        if (normalizedAction == UiNavActions.SCROLL || normalizedAction == ACTION_PAGINATE) {
            return@withContext if (bindings != null) {
                handleScrollAction(bindings, postPrepId, normalizedAction, params)
            } else {
                fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "UI shell is not attached")
            }
        }
        if (!target.enabled) {
            return@withContext targetOutcome(
                target, visible, boundsDp, ok = false, executed = false, mutated = false,
                errorCode = UiNavErrorCodes.STEP_FAILED, message = "Target '$postPrepId' is disabled",
            )
        }
        executeTargetAction(bindings, target, postPrepId, normalizedAction, params, visible, boundsDp)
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

    private suspend fun executeSwitchAction(
        target: RegisteredUiTarget,
        normalizedId: String,
        desired: Boolean?,
        visible: Boolean,
        boundsDp: UiRectDp?,
    ): UiActionExecutionOutcome {
        val initialChecked = target.checked
        if (desired != null && initialChecked == desired) {
            return targetOutcome(target, visible, boundsDp, ok = true, executed = false, mutated = false)
        }
        val actionLabel = when (desired) {
            true -> ACTION_ENABLE
            false -> ACTION_DISABLE
            null -> ACTION_TOGGLE
        }
        val cb = target.onClick ?: return unsupported(normalizedId, actionLabel, target, visible, boundsDp)
        val expectedChecked = desired ?: initialChecked?.not()
        cb.invoke()
        var updated = findCurrentTarget(normalizedId, target.token)
        if (expectedChecked != null && updated?.checked != expectedChecked) {
            // Wait for async DataStore / ViewModel state commit before snapshotting `checked`.
            withTimeoutOrNull(STATE_UPDATE_TIMEOUT_MS) {
                while (true) {
                    val current = findCurrentTarget(normalizedId, target.token)
                    if (current != null && current.checked == expectedChecked) {
                        updated = current
                        break
                    }
                    delay(SWITCH_POLL_INTERVAL_MS)
                }
            }
            updated = findCurrentTarget(normalizedId, target.token) ?: updated
        }
        val resolvedChecked = updated?.checked ?: expectedChecked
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
            if (AppUiAutomationActionHandlers.handleDirectionalScroll(bindings, container, normalizedAction, params)) {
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
    ): List<RegisteredUiTarget> = AppUiAutomationDetailAndServerSupport.filterTargetsWithParams(all, params)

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
        const val TARGET_ARTIST_PAGE_STYLE = "settings.personalization.artist_page_style"
        const val STATE_UPDATE_TIMEOUT_MS = 1_500L
        const val SWITCH_POLL_INTERVAL_MS = 20L

        val SEARCH_INPUT_ACTIONS = setOf(ACTION_READ, UiNavActions.INPUT_TEXT, ACTION_CLEAR, UiNavActions.SUBMIT)
        val SCROLL_FAMILY_ACTIONS = setOf(ACTION_LOCATE, UiNavActions.SCROLL, ACTION_PAGINATE)
        val NUMERIC_PARAM_TYPES = setOf("float", "double", "number", "int", "integer")
    }
}
