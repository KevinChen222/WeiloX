package com.amplayer.navidrome.widget

import android.content.Context
import com.amplayer.navidrome.core.playback.PlaybackController
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Narrow, `positionMs`-free snapshot for Glance widget updates so playback progress ticks
 * never trigger widget DataStore writes or RemoteViews redraws.
 */
internal data class GlanceWidgetTrackSnapshot(
    val songId: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val isPlaying: Boolean = false,
)

/**
 * Application-scoped synchronizer that pushes playback track/play-state changes to Glance
 * widgets even when the UI is backgrounded or destroyed (e.g., Bluetooth / notification / lockscreen skips).
 */
@Singleton
class GlanceWidgetSync internal constructor(
    private val playbackController: PlaybackController,
    private val updateWidget: suspend (GlanceWidgetTrackSnapshot) -> Unit,
    private val scope: CoroutineScope,
    private val updateWidgetWithContext: (suspend (GlanceWidgetTrackSnapshot, Context) -> Unit)? = null,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        playbackController: PlaybackController,
    ) : this(
        playbackController = playbackController,
        updateWidget = { snapshot ->
            AmGlanceWidget.updateAllFromPlayback(
                context = context,
                title = snapshot.title,
                artist = snapshot.artist,
                isPlaying = snapshot.isPlaying,
            )
        },
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        updateWidgetWithContext = { snapshot, localizedContext ->
            AmGlanceWidget.updateAllFromPlayback(
                context = context,
                title = snapshot.title,
                artist = snapshot.artist,
                isPlaying = snapshot.isPlaying,
                stringContext = localizedContext,
            )
        },
    )

    private val started = AtomicBoolean(false)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            playbackController.playbackState
                .map { state ->
                    GlanceWidgetTrackSnapshot(
                        songId = state.currentSong?.id,
                        title = state.currentSong?.title,
                        artist = state.currentSong?.displayArtist,
                        isPlaying = state.isPlaying,
                    )
                }
                .distinctUntilChanged()
                .collectLatest { snapshot ->
                    updateWidget(snapshot)
                }
        }
    }

    fun refreshForLocaleChange(localizedContext: Context) {
        val state = playbackController.playbackState.value
        val snapshot = GlanceWidgetTrackSnapshot(
            songId = state.currentSong?.id,
            title = state.currentSong?.title,
            artist = state.currentSong?.displayArtist,
            isPlaying = state.isPlaying,
        )
        scope.launch {
            val updater = updateWidgetWithContext
            if (updater != null) {
                updater(snapshot, localizedContext)
            } else {
                updateWidget(snapshot)
            }
        }
    }
}
