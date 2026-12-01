package com.amplayer.navidrome.debug.motionlab

import androidx.compose.runtime.Composable

@Composable
internal fun MotionLabOverlay(
    visible: Boolean,
    onDismiss: () -> Unit,
) {
    if (visible) {
        MotionLabScreen(onDismiss = onDismiss)
    }
}
