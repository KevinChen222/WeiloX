package com.amplayer.navidrome.core.liquidglass.optics

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

/**
 * Opaque handle to a recorded Liquid Glass backdrop layer.
 *
 * Encapsulates `com.kyant.backdrop.backdrops.LayerBackdrop` inside `:core:liquidglass` so
 * downstream UI modules never import or depend directly on `kyant0:backdrop`.
 */
@Stable
class LiquidBackdrop internal constructor(
    internal val raw: LayerBackdrop,
    internal val recordingToken: Any = raw,
)

val LocalLiquidBackdrop: ProvidableCompositionLocal<LiquidBackdrop?> =
    staticCompositionLocalOf { null }

/**
 * Remembers a single offscreen [LiquidBackdrop] capture handle wrapped with a per-backdrop
 * [LiquidBackdropRecordingGuard] token so nested glass surfaces never self-sample while this
 * backdrop layer is recording, while sibling nested backdrops inside an outer source remain safe
 * to sample.
 */
@Composable
fun rememberLiquidBackdrop(): LiquidBackdrop {
    val recordingToken = remember { Any() }
    val raw = rememberLayerBackdrop {
        LiquidBackdropRecordingGuard.whileRecording(recordingToken) {
            drawContent()
        }
    }
    return remember(raw, recordingToken) { LiquidBackdrop(raw, recordingToken) }
}

/**
 * Marks a container as a Liquid Glass capture source on Android 13 (API 33)+.
 *
 * Pass `enabled = false` when no consumer is actively sampling this backdrop (e.g., an idle menu
 * backdrop or during high-speed page transitions) to eliminate unnecessary full-screen offscreen
 * RenderNode recording and reduce GPU thermal load.
 */
fun Modifier.liquidGlassSource(
    backdrop: LiquidBackdrop?,
    enabled: Boolean = true,
): Modifier =
    if (enabled && backdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        this.layerBackdrop(backdrop.raw)
    } else {
        this
    }
