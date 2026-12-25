package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.painter.Painter

/**
 * Owns mounted source-card cover painters and browse-screen top-chrome proxy states for
 * [AlbumZoomController], keeping source registration isolated from transition choreography.
 */
@Stable
internal class AlbumZoomSourceRegistry {
    /** Live already-decoded painters registered by mounted source cards (cleared on dispose). */
    private val sourceCoverPainters = HashMap<String, Painter>()

    /** Live root-space bounds resolvers registered by mounted source cards for on-demand close checks. */
    private val sourceLiveBoundsResolvers = HashMap<String, () -> AlbumZoomLiveAnchorSnapshot?>()

    /** Live top-chrome proxy layers registered by mounted source browse screens (cleared on dispose). */
    private val sourceTopChromes = HashMap<AlbumZoomTopChromeKey, AlbumZoomSourceTopChromeState>()
    private var sourceTopChromeVersion: Int by mutableIntStateOf(0)

    fun registerSourceLiveBoundsResolver(
        sourceKey: String,
        resolver: () -> AlbumZoomLiveAnchorSnapshot?,
    ) {
        sourceLiveBoundsResolvers[sourceKey] = resolver
    }

    fun unregisterSourceLiveBoundsResolver(
        sourceKey: String,
        resolver: () -> AlbumZoomLiveAnchorSnapshot?,
    ) {
        if (sourceLiveBoundsResolvers[sourceKey] === resolver) {
            sourceLiveBoundsResolvers.remove(sourceKey)
        }
    }

    fun resolveSourceLiveBounds(sourceKey: String): AlbumZoomLiveAnchorSnapshot? =
        sourceLiveBoundsResolvers[sourceKey]?.invoke()

    fun registerSourceCoverPainter(sourceKey: String, painter: Painter?) {
        if (painter == null) {
            sourceCoverPainters.remove(sourceKey)
        } else {
            sourceCoverPainters[sourceKey] = painter
        }
    }

    fun resolveSourceCoverPainter(sourceKey: String): Painter? =
        sourceCoverPainters[sourceKey]

    fun removeSourceCoverPainter(sourceKey: String) {
        sourceCoverPainters.remove(sourceKey)
    }

    fun registerSourceTopChrome(
        key: AlbumZoomTopChromeKey,
        state: AlbumZoomSourceTopChromeState,
    ) {
        sourceTopChromes[key] = state
        sourceTopChromeVersion += 1
    }

    fun unregisterSourceTopChrome(
        key: AlbumZoomTopChromeKey,
        state: AlbumZoomSourceTopChromeState,
    ) {
        if (sourceTopChromes[key] === state) {
            sourceTopChromes.remove(key)
            sourceTopChromeVersion += 1
        }
    }

    fun resolveSourceTopChrome(key: AlbumZoomTopChromeKey): AlbumZoomSourceTopChromeState? {
        // Read snapshot version so Layer D invalidates cleanly when a source top chrome attaches/disposes.
        return sourceTopChromeVersion.let { sourceTopChromes[key] }
    }

    fun peekSourceTopChrome(key: AlbumZoomTopChromeKey): AlbumZoomSourceTopChromeState? =
        sourceTopChromes[key]
}
