package com.amplayer.navidrome.automation.diagnostics

import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import com.amplayer.navidrome.automation.ui.UiAutomationRegistry
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSampleSink
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSourceSampler
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSourceDescriptor
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

internal data class NavTransitionSampleSnapshot(
    val route: String?,
    val libraryTitleOverlayAlpha: Float,
    val libraryTitleInlineAlpha: Float,
    val libraryTitleLargeAlpha: Float,
    val libraryScrollOffsetDp: Float,
    val libraryTitlePinned: Boolean,
    val libraryTitleZoomActive: Boolean,
    val libraryTitleZoomProgress: Float,
    val albumZoomActive: Boolean,
    val albumZoomProgress: Float,
    val albumZoomPhase: String?,
    val playerSheetProgress: Float,
    val navBackstackDepth: Int,
    val scrollAnchorIndex: Int?,
    val scrollAnchorOffsetPx: Int?,
)

internal interface NavFrameScheduler {
    fun start(onFrame: (frameTimeNanos: Long) -> Unit)
    fun stop()
}

private class ChoreographerNavFrameScheduler : NavFrameScheduler {
    private val lock = Any()
    private var activeCallback: Choreographer.FrameCallback? = null
    private var activeHandler: Handler? = null

    override fun start(onFrame: (frameTimeNanos: Long) -> Unit) {
        val mainLooper = Looper.getMainLooper() ?: return
        val handler = Handler(mainLooper)
        val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                val shouldContinue = synchronized(lock) { activeCallback === this }
                if (!shouldContinue) return
                onFrame(frameTimeNanos)
                val stillActive = synchronized(lock) { activeCallback === this }
                if (stillActive && DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_NAVIGATION)) {
                    Choreographer.getInstance().postFrameCallback(this)
                }
            }
        }
        synchronized(lock) {
            stopLocked()
            activeHandler = handler
            activeCallback = callback
        }
        if (Looper.myLooper() === mainLooper) {
            Choreographer.getInstance().postFrameCallback(callback)
        } else {
            handler.post {
                val stillActive = synchronized(lock) { activeCallback === callback }
                if (stillActive) {
                    Choreographer.getInstance().postFrameCallback(callback)
                }
            }
        }
    }

    override fun stop() {
        synchronized(lock) {
            stopLocked()
        }
    }

    private fun stopLocked() {
        val callback = activeCallback ?: return
        val handler = activeHandler
        activeCallback = null
        activeHandler = null
        val mainLooper = Looper.getMainLooper() ?: return
        if (Looper.myLooper() === mainLooper) {
            Choreographer.getInstance().removeFrameCallback(callback)
        } else {
            (handler ?: Handler(mainLooper)).post {
                Choreographer.getInstance().removeFrameCallback(callback)
            }
        }
    }
}

@Serializable
private data class NavTransitionSnapshotDto(
    val sourceId: String,
    val schemaVersion: Int,
    val unitSummary: String,
    val supportedModes: List<String>,
    val costTier: String,
    val sensitivityLevel: String,
    val active: Boolean,
    val correlationId: String? = null,
    val route: String? = null,
    val libraryTitleOverlayAlpha: Float = 0f,
    val libraryTitleInlineAlpha: Float = 0f,
    val libraryTitleLargeAlpha: Float = 0f,
    val libraryScrollOffsetDp: Float = 0f,
    val libraryTitlePinned: Boolean = false,
    val libraryTitleZoomActive: Boolean = false,
    val libraryTitleZoomProgress: Float = 0f,
    val albumZoomActive: Boolean = false,
    val albumZoomProgress: Float = 0f,
    val albumZoomPhase: String? = null,
    val playerSheetProgress: Float = 0f,
    val navBackstackDepth: Int = 0,
    val scrollAnchorIndex: Int? = null,
    val scrollAnchorOffsetPx: Int? = null,
)

@Singleton
class NavTransitionDiagnosticSource internal constructor(
    private val sampleStateProvider: () -> NavTransitionSampleSnapshot?,
    private val frameScheduler: NavFrameScheduler = ChoreographerNavFrameScheduler(),
) : DiagnosticsSource, DiagnosticsFrameSourceSampler {

    @Inject
    constructor(
        registry: UiAutomationRegistry,
    ) : this(
        sampleStateProvider = { readRegistrySnapshot(registry) },
    )

    private class RegisteredMetricKeys(
        val overlayAlpha: Int,
        val inlineAlpha: Int,
        val largeAlpha: Int,
        val scrollOffsetDp: Int,
        val titlePinned: Int,
        val titleZoomProgress: Int,
        val albumZoomProgress: Int,
        val albumZoomActive: Int,
        val playerSheetProgress: Int,
        val navBackstackDepth: Int,
    )

    private class ActiveSamplingSession(
        val sink: DiagnosticsFrameSampleSink,
        val keys: RegisteredMetricKeys,
    )

    override val descriptor: DiagnosticsSourceDescriptor = DiagnosticsSourceDescriptor(
        id = SOURCE_ID,
        domain = DOMAIN,
        gateBit = DiagnosticsGate.BIT_NAVIGATION,
        summary = "Navigation route, scroll collapse, library title zoom, and album zoom telemetry " +
            "(units=$UNIT_SUMMARY, modes=${SUPPORTED_MODES.joinToString(",")}, " +
            "cost=$COST_TIER, sensitivity=$SENSITIVITY_LEVEL)",
        redactionPolicy = SENSITIVITY_LEVEL,
        schemaVersion = SCHEMA_VERSION,
    )

    override val samplerId: String = SOURCE_ID

    override val requiredGateBits: Long = DiagnosticsGate.BIT_NAVIGATION

    private val lock = Any()

    @Volatile
    private var activeSession: ActiveSamplingSession? = null

    override fun start(sink: DiagnosticsFrameSampleSink) {
        val keys = registerKeys(sink)
        val session = ActiveSamplingSession(sink = sink, keys = keys)
        synchronized(lock) {
            activeSession = session
        }
        frameScheduler.start { frameTimeNanos ->
            emitFrame(session = session, monoNanos = frameTimeNanos, stepIndex = -1)
        }
    }

    override fun stop() {
        synchronized(lock) {
            activeSession = null
        }
        frameScheduler.stop()
    }

    override fun sampleNow(
        sink: DiagnosticsFrameSampleSink,
        monoNanos: Long,
        stepIndex: Int,
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_NAVIGATION)) return
        val session = activeSession?.takeIf { it.sink === sink }
            ?: ActiveSamplingSession(sink = sink, keys = registerKeys(sink))
        emitFrame(session = session, monoNanos = monoNanos, stepIndex = stepIndex)
    }

    override suspend fun collectSnapshotJson(
        correlationId: String?,
        maxBytes: Int,
    ): String {
        val active = isActive()
        val snap = if (active) sampleStateProvider() else null
        val dto = NavTransitionSnapshotDto(
            sourceId = SOURCE_ID,
            schemaVersion = SCHEMA_VERSION,
            unitSummary = UNIT_SUMMARY,
            supportedModes = SUPPORTED_MODES,
            costTier = COST_TIER,
            sensitivityLevel = SENSITIVITY_LEVEL,
            active = active,
            correlationId = correlationId,
            route = snap?.route,
            libraryTitleOverlayAlpha = snap?.libraryTitleOverlayAlpha ?: 0f,
            libraryTitleInlineAlpha = snap?.libraryTitleInlineAlpha ?: 0f,
            libraryTitleLargeAlpha = snap?.libraryTitleLargeAlpha ?: 0f,
            libraryScrollOffsetDp = snap?.libraryScrollOffsetDp ?: 0f,
            libraryTitlePinned = snap?.libraryTitlePinned ?: false,
            libraryTitleZoomActive = snap?.libraryTitleZoomActive ?: false,
            libraryTitleZoomProgress = snap?.libraryTitleZoomProgress ?: 0f,
            albumZoomActive = snap?.albumZoomActive ?: false,
            albumZoomProgress = snap?.albumZoomProgress ?: 0f,
            albumZoomPhase = snap?.albumZoomPhase,
            playerSheetProgress = snap?.playerSheetProgress ?: 0f,
            navBackstackDepth = snap?.navBackstackDepth ?: 0,
            scrollAnchorIndex = snap?.scrollAnchorIndex,
            scrollAnchorOffsetPx = snap?.scrollAnchorOffsetPx,
        )
        return AutomationJson.encodeToString(dto)
    }

    private fun emitFrame(
        session: ActiveSamplingSession,
        monoNanos: Long,
        stepIndex: Int,
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_NAVIGATION)) return
        val snap = sampleStateProvider() ?: return
        val sink = session.sink
        if (!sink.beginFrame(monoNanos = monoNanos, stepIndex = stepIndex)) return
        val k = session.keys
        sink.putMetric(k.overlayAlpha, snap.libraryTitleOverlayAlpha)
        sink.putMetric(k.inlineAlpha, snap.libraryTitleInlineAlpha)
        sink.putMetric(k.largeAlpha, snap.libraryTitleLargeAlpha)
        sink.putMetric(k.scrollOffsetDp, snap.libraryScrollOffsetDp)
        sink.putMetric(k.titlePinned, if (snap.libraryTitlePinned) 1f else 0f)
        sink.putMetric(k.titleZoomProgress, snap.libraryTitleZoomProgress)
        sink.putMetric(k.albumZoomProgress, snap.albumZoomProgress)
        sink.putMetric(k.albumZoomActive, if (snap.albumZoomActive) 1f else 0f)
        sink.putMetric(k.playerSheetProgress, snap.playerSheetProgress)
        sink.putMetric(k.navBackstackDepth, snap.navBackstackDepth.toFloat())
        sink.commitFrame()
    }

    private fun registerKeys(sink: DiagnosticsFrameSampleSink): RegisteredMetricKeys =
        RegisteredMetricKeys(
            overlayAlpha = sink.registerMetricKey(METRIC_LIBRARY_TITLE_OVERLAY_ALPHA),
            inlineAlpha = sink.registerMetricKey(METRIC_LIBRARY_TITLE_INLINE_ALPHA),
            largeAlpha = sink.registerMetricKey(METRIC_LIBRARY_TITLE_LARGE_ALPHA),
            scrollOffsetDp = sink.registerMetricKey(METRIC_LIBRARY_SCROLL_OFFSET_DP),
            titlePinned = sink.registerMetricKey(METRIC_LIBRARY_TITLE_PINNED),
            titleZoomProgress = sink.registerMetricKey(METRIC_LIBRARY_TITLE_ZOOM_PROGRESS),
            albumZoomProgress = sink.registerMetricKey(METRIC_ALBUM_ZOOM_PROGRESS),
            albumZoomActive = sink.registerMetricKey(METRIC_ALBUM_ZOOM_ACTIVE),
            playerSheetProgress = sink.registerMetricKey(METRIC_PLAYER_SHEET_PROGRESS),
            navBackstackDepth = sink.registerMetricKey(METRIC_NAV_BACKSTACK_DEPTH),
        )

    companion object {
        const val SOURCE_ID: String = "nav.transition"
        const val DOMAIN: String = "navigation"
        const val SCHEMA_VERSION: Int = 1
        const val UNIT_SUMMARY: String = "dp/alpha/progress"
        val SUPPORTED_MODES: List<String> = listOf("trace", "shots", "video")
        const val COST_TIER: String = "low"
        const val SENSITIVITY_LEVEL: String = "none"

        const val METRIC_LIBRARY_TITLE_OVERLAY_ALPHA: String = "library.title.overlay.alpha"
        const val METRIC_LIBRARY_TITLE_INLINE_ALPHA: String = "library.title.inline.alpha"
        const val METRIC_LIBRARY_TITLE_LARGE_ALPHA: String = "library.title.large.alpha"
        const val METRIC_LIBRARY_SCROLL_OFFSET_DP: String = "library.scroll.offset.dp"
        const val METRIC_LIBRARY_TITLE_PINNED: String = "library.title.pinned"
        const val METRIC_LIBRARY_TITLE_ZOOM_PROGRESS: String = "library.title.zoom.progress"
        const val METRIC_ALBUM_ZOOM_PROGRESS: String = "album.zoom.progress"
        const val METRIC_ALBUM_ZOOM_ACTIVE: String = "album.zoom.active"
        const val METRIC_PLAYER_SHEET_PROGRESS: String = "player.sheet.progress"
        const val METRIC_NAV_BACKSTACK_DEPTH: String = "nav.backstack.depth"

        private fun readRegistrySnapshot(registry: UiAutomationRegistry): NavTransitionSampleSnapshot? {
            val bindings = registry.bindings ?: return null
            val density = bindings.densityProvider().coerceAtLeast(1f)
            val libraryContainer = registry.findScrollContainer("library")
                ?: registry.snapshotScrollContainers().values.firstOrNull { it.collapseState != null }
            val collapseState = libraryContainer?.collapseState
            val scrollOffsetPx = when {
                libraryContainer?.listState != null -> {
                    val state = libraryContainer.listState
                    if (state.firstVisibleItemIndex == 0) {
                        state.firstVisibleItemScrollOffset.toFloat()
                    } else {
                        (libraryContainer.collapseEndDp + libraryContainer.pinThresholdDp) * density + 1f
                    }
                }
                libraryContainer?.gridState != null -> {
                    val state = libraryContainer.gridState
                    if (state.firstVisibleItemIndex == 0) {
                        state.firstVisibleItemScrollOffset.toFloat()
                    } else {
                        (libraryContainer.collapseEndDp + libraryContainer.pinThresholdDp) * density + 1f
                    }
                }
                libraryContainer?.scrollState != null -> libraryContainer.scrollState.value.toFloat()
                else -> libraryContainer?.scrollAnchor?.savedPosition?.firstVisibleItemScrollOffset?.toFloat() ?: 0f
            }
            val scrollOffsetDp = (scrollOffsetPx / density).coerceAtLeast(0f)
            val isPinned = collapseState?.isPinned == true

            val titleZoom = bindings.libraryTitleZoomRegistry
            val titleZoomActive = titleZoom?.isFlightActive == true
            val titleZoomProgress = if (titleZoom != null && titleZoomActive) {
                titleZoom.observeFlightExpandFraction().takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
            } else {
                0f
            }
            val overlayAlpha = when {
                titleZoom == null || !titleZoomActive -> 0f
                titleZoom.isOffscreenDissolving -> 0.5f
                else -> 1f
            }
            val targetIsInline = titleZoom?.liveTargetGeometry?.isInlineTopBarTitle
            val rawLargeAlpha = collapseState?.largeTitleAlpha()?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
                ?: if (isPinned) 0f else 1f
            val largeAlpha = if (titleZoomActive && targetIsInline == false) 0f else rawLargeAlpha
            val inlineAlpha = if (isPinned && !(titleZoomActive && targetIsInline == true)) 1f else 0f

            val albumZoom = bindings.albumZoomController
            val albumZoomActive = albumZoom?.isActive == true
            val albumZoomProgress = if (albumZoom != null && albumZoomActive) {
                albumZoom.effectiveVisualProgress.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
            } else {
                0f
            }
            val playerSheetProgress = when {
                bindings.playerSheetState.isExpanded -> 1f
                bindings.playerSheetState.isVisible -> 0.5f
                else -> 0f
            }
            val savedAnchor = libraryContainer?.scrollAnchor?.savedPosition
            return NavTransitionSampleSnapshot(
                route = registry.currentRouteOrNull(),
                libraryTitleOverlayAlpha = overlayAlpha,
                libraryTitleInlineAlpha = inlineAlpha,
                libraryTitleLargeAlpha = largeAlpha,
                libraryScrollOffsetDp = scrollOffsetDp,
                libraryTitlePinned = isPinned,
                libraryTitleZoomActive = titleZoomActive,
                libraryTitleZoomProgress = titleZoomProgress,
                albumZoomActive = albumZoomActive,
                albumZoomProgress = albumZoomProgress,
                albumZoomPhase = if (albumZoom != null && albumZoomActive) albumZoom.phase.name else null,
                playerSheetProgress = playerSheetProgress,
                navBackstackDepth = bindings.navState.backStack.size,
                scrollAnchorIndex = savedAnchor?.firstVisibleItemIndex,
                scrollAnchorOffsetPx = savedAnchor?.firstVisibleItemScrollOffset,
            )
        }
    }
}
