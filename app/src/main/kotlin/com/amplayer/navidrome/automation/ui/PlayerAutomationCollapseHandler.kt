package com.amplayer.navidrome.automation.ui

import com.amplayer.navidrome.core.automation.navigation.UiExecutionMode
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import java.util.Locale
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.withContext

/**
 * Handles semantic `dismiss` on `player` / `player.collapse` so automation collapses the
 * full-screen Now Playing sheet through the real spring transition animation (compatible with
 * `capture:s:video`).
 */
internal object PlayerAutomationCollapseHandler {

    private val SUPPORTED_DISMISS_MODES: Set<String> = setOf("scrim", "back", "button")

    fun shouldHandle(targetId: String, action: String): Boolean {
        val id = targetId.trim()
        val act = action.trim().lowercase(Locale.ROOT)
        return act == UiNavActions.DISMISS && (id == "player" || id == "player.collapse")
    }

    suspend fun handleDismiss(
        registry: UiAutomationRegistry,
        targetId: String,
        params: Map<String, String>,
        uiDispatcher: CoroutineContext,
    ): UiActionExecutionOutcome = withContext(uiDispatcher) {
        val bindings = registry.bindings
            ?: return@withContext UiActionExecutionOutcome(
                ok = false,
                errorCode = UiNavErrorCodes.BRIDGE_UNAVAILABLE,
                message = "UI shell is not attached",
            )
        val mode = params["mode"]?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: "back"
        if (mode !in SUPPORTED_DISMISS_MODES) {
            return@withContext UiActionExecutionOutcome(
                ok = false,
                errorCode = UiNavErrorCodes.INVALID_ARGUMENT,
                message = "Unsupported dismiss mode '$mode'; expected scrim, back, or button",
            )
        }
        if (!bindings.playerSheetState.isExpanded) {
            return@withContext UiActionExecutionOutcome(
                ok = false,
                errorCode = UiNavErrorCodes.TARGET_NOT_FOUND,
                message = "Now Playing sheet is not expanded",
            )
        }
        val collapseTarget = registry.findTargetsById("player.collapse").firstOrNull()
        val density = bindings.densityProvider()
        val boundsDp = collapseTarget?.boundsPx?.toUiRectDp(density)
        if (mode == "button" || targetId.trim() == "player.collapse") {
            val cb = collapseTarget?.onClick
            if (cb != null) {
                cb.invoke()
            } else {
                bindings.playerSheetState.collapse()
            }
        } else {
            bindings.playerSheetState.collapse()
        }
        UiActionExecutionOutcome(
            ok = true,
            actionExecuted = true,
            executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
            visible = true,
            enabled = true,
            value = mode,
            boundsDp = boundsDp,
            mutationCommitted = false,
        )
    }
}
