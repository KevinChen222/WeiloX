package com.amplayer.navidrome.automation.diagnostics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.automation.AdbAutomationEntryPoint
import dagger.hilt.android.EntryPointAccessors

/**
 * Optional 8x8 px high-contrast corner sync marker rendered strictly while a `video` diagnostics
 * session with `syncMarker = true` is running; renders zero nodes and zero frames when inactive.
 */
@Composable
internal fun DiagnosticsSyncMarkerOverlay() {
    val appContext = LocalContext.current.applicationContext
    val coordinator = remember(appContext) {
        EntryPointAccessors.fromApplication(
            appContext,
            AdbAutomationEntryPoint::class.java,
        ).diagnosticsSessionCoordinator()
    }
    val active by coordinator.syncMarkerActive.collectAsStateWithLifecycle()
    if (!active) return

    val markerSizeDp = with(LocalDensity.current) { SYNC_MARKER_PX.toDp() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(SYNC_MARKER_Z_INDEX),
        contentAlignment = Alignment.TopEnd,
    ) {
        Canvas(
            modifier = Modifier
                .size(markerSizeDp)
                .clearAndSetSemantics {},
        ) {
            drawRect(color = Color.Black)
            val inset = size.minDimension * 0.25f
            drawRect(
                color = SYNC_MARKER_CORE_COLOR,
                topLeft = Offset(inset, inset),
                size = Size(size.width - inset * 2f, size.height - inset * 2f),
            )
        }
    }
}

private const val SYNC_MARKER_PX: Float = 8f
private const val SYNC_MARKER_Z_INDEX: Float = 99f
private val SYNC_MARKER_CORE_COLOR: Color = Color(0xFF00FF00)
