package com.amplayer.navidrome.automation.diagnostics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
 * Optional 16x16 px high-contrast corner sync marker (`4 px` dark border + `8x8 px` `#00FF00` core,
 * inset `4 px` from the top-right edge) rendered strictly while a `video` diagnostics session with
 * `syncMarker = true` is running; renders zero nodes and zero frames when inactive.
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

    val density = LocalDensity.current
    val markerSizeDp = with(density) { SYNC_MARKER_OUTER_PX.toDp() }
    val cornerInsetDp = with(density) { SYNC_MARKER_CORNER_INSET_PX.toDp() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(SYNC_MARKER_Z_INDEX),
        contentAlignment = Alignment.TopEnd,
    ) {
        Canvas(
            modifier = Modifier
                .padding(top = cornerInsetDp, end = cornerInsetDp)
                .size(markerSizeDp)
                .clearAndSetSemantics {},
        ) {
            drawRect(color = Color.Black)
            val borderPx = ((size.minDimension - SYNC_MARKER_CORE_PX) / 2f).coerceAtLeast(size.minDimension * 0.25f)
            drawRect(
                color = SYNC_MARKER_CORE_COLOR,
                topLeft = Offset(borderPx, borderPx),
                size = Size(size.width - borderPx * 2f, size.height - borderPx * 2f),
            )
        }
    }
}

private const val SYNC_MARKER_OUTER_PX: Float = 16f
private const val SYNC_MARKER_CORE_PX: Float = 8f
private const val SYNC_MARKER_CORNER_INSET_PX: Float = 4f
private const val SYNC_MARKER_Z_INDEX: Float = 99f
private val SYNC_MARKER_CORE_COLOR: Color = Color(0xFF00FF00)
