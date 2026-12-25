package com.amplayer.navidrome.core.designsystem.automation

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier

/**
 * Lightweight, dependency-free target descriptor passed from shared UI modules
 * (`:core:designsystem-am`, `:core:miniplayer`, `:core:lyrics-ui`) to the `:app`
 * automation registry without introducing a dependency on `:core:automation`.
 */
data class AutomationTargetHookSpec(
    val id: String,
    val role: String = "button",
    val label: String? = null,
    val dataId: String? = null,
    val entryId: String? = null,
    val occurrence: Int? = null,
    val enabled: Boolean = true,
    val checked: Boolean? = null,
    val selected: Boolean? = null,
    val value: String? = null,
    val interactive: Boolean = true,
    val onClick: (() -> Unit)? = null,
    val onLongClick: (() -> Unit)? = null,
    val onSetSlider: ((Float) -> Unit)? = null,
    val onInputText: ((String) -> Unit)? = null,
)

/**
 * Optional decorator installed by `:app` to attach semantic automation target metadata
 * inside core UI components. Defaults to a zero-overhead no-op in tests and standalone previews.
 */
val LocalAutomationTargetDecorator: ProvidableCompositionLocal<(AutomationTargetHookSpec) -> Modifier> =
    staticCompositionLocalOf { { Modifier } }

/**
 * Optional modal overlay registrar installed by `:app` so shared modal/sheet/dialog
 * components mark underlying UI targets as occluded while open.
 */
val LocalAutomationOverlayRegistrar: ProvidableCompositionLocal<
    (@Composable (overlayId: String, occludedPrefix: String, allowedPrefixes: List<String>, onDismiss: () -> Unit) -> Unit)?
> = staticCompositionLocalOf { null }

/**
 * Optional scroll container registrar installed by `:app` for shared scrollable viewports.
 */
val LocalAutomationScrollContainerRegistrar: ProvidableCompositionLocal<
    (@Composable (containerId: String, listState: LazyListState?, scrollState: ScrollState?) -> Unit)?
> = staticCompositionLocalOf { null }

/**
 * Attaches an automation target via [LocalAutomationTargetDecorator] without adding a
 * `:core:automation` dependency to shared UI modules.
 */
@Composable
fun Modifier.automationTargetHook(spec: AutomationTargetHookSpec): Modifier {
    val decorator = LocalAutomationTargetDecorator.current
    return this.then(decorator(spec))
}

/**
 * Registers a modal/sheet/dialog overlay with the active automation host while composed.
 */
@Composable
fun RegisterAutomationOverlayHook(
    overlayId: String,
    occludedPrefix: String = "*",
    allowedPrefixes: List<String> = emptyList(),
    onDismiss: () -> Unit = {},
) {
    LocalAutomationOverlayRegistrar.current?.invoke(overlayId, occludedPrefix, allowedPrefixes, onDismiss)
}

/**
 * Registers a scrollable viewport with the active automation host while composed.
 */
@Composable
fun RegisterAutomationScrollHook(
    containerId: String,
    listState: LazyListState? = null,
    scrollState: ScrollState? = null,
) {
    LocalAutomationScrollContainerRegistrar.current?.invoke(containerId, listState, scrollState)
}
