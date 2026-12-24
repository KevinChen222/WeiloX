package com.amplayer.navidrome.automation.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState

@Composable
internal fun RegisterAutomationOverlay(
    overlayId: String,
    occludedTargetPrefix: String,
    onBack: () -> Unit,
) {
    val registry = LocalUiAutomationRegistry.current ?: return
    val currentOnBack = rememberUpdatedState(onBack)
    DisposableEffect(registry, overlayId, occludedTargetPrefix) {
        val overlay = RegisteredLocalOverlay(
            token = registry.nextToken(),
            overlayId = overlayId,
            occludedTargetPrefix = occludedTargetPrefix,
            onBack = { currentOnBack.value.invoke() },
        )
        registry.registerLocalOverlay(overlay)
        onDispose { registry.unregisterLocalOverlay(overlay) }
    }
}
