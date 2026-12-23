package com.amplayer.navidrome.automation.diagnostics

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.FrameMetrics
import android.view.Window
import com.amplayer.navidrome.automation.AppAutomationLifecycleObserver
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSampleSink
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSourceSampler
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSourceDescriptor
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
private data class FrameTimingSnapshotDto(
    val sourceId: String,
    val schemaVersion: Int,
    val unitSummary: String,
    val supportedModes: List<String>,
    val costTier: String,
    val sensitivityLevel: String,
    val active: Boolean,
    val correlationId: String? = null,
    val displayRefreshHz: Float = 60f,
    val frameBudgetMs: Float = 16.667f,
    val sampledFrames: Long = 0L,
    val jankyFrames: Long = 0L,
    val metricsCallbacksDropped: Int = 0,
    val lastFrameDurationMs: Float = 0f,
    val maxFrameDurationMs: Float = 0f,
)

@Singleton
class FrameTimingDiagnosticSource internal constructor(
    private val activityProvider: () -> Activity?,
) : DiagnosticsSource, DiagnosticsFrameSourceSampler {

    @Inject
    constructor(
        lifecycleObserver: AppAutomationLifecycleObserver,
    ) : this(
        activityProvider = lifecycleObserver::currentActivity,
    )

    internal class RegisteredMetricKeys(
        val totalDurationMs: Int,
        val budgetMs: Int,
        val refreshHz: Int,
        val layoutMeasureMs: Int,
        val drawMs: Int,
        val syncMs: Int,
        val commandIssueMs: Int,
    )

    internal class ActiveCaptureState(
        val sink: DiagnosticsFrameSampleSink,
        val keys: RegisteredMetricKeys,
        val refreshHz: Float,
        val fallbackBudgetMs: Float,
        val windowRef: WeakReference<Window>?,
        val listener: Window.OnFrameMetricsAvailableListener?,
        val handlerThread: HandlerThread?,
        val active: AtomicBoolean = AtomicBoolean(true),
    )

    override val descriptor: DiagnosticsSourceDescriptor = DiagnosticsSourceDescriptor(
        id = SOURCE_ID,
        domain = DOMAIN,
        gateBit = DiagnosticsGate.BIT_RENDER_METRICS,
        summary = "Window FrameMetrics timing, refresh budget, jank, and dropped-callback telemetry " +
            "(units=$UNIT_SUMMARY, modes=${SUPPORTED_MODES.joinToString(",")}, " +
            "cost=$COST_TIER, sensitivity=$SENSITIVITY_LEVEL)",
        redactionPolicy = SENSITIVITY_LEVEL,
        schemaVersion = SCHEMA_VERSION,
    )

    override val samplerId: String = SOURCE_ID

    override val requiredGateBits: Long = DiagnosticsGate.BIT_RENDER_METRICS

    private val lock = Any()

    @Volatile
    private var activeCapture: ActiveCaptureState? = null

    private val sampledFrames = AtomicLong(0L)
    private val jankyFrames = AtomicLong(0L)
    private val droppedCallbacks = AtomicInteger(0)

    @Volatile
    private var lastRefreshHz: Float = DEFAULT_REFRESH_HZ

    @Volatile
    private var lastBudgetMs: Float = 1_000f / DEFAULT_REFRESH_HZ

    @Volatile
    private var lastFrameDurationMs: Float = 0f

    @Volatile
    private var maxFrameDurationMs: Float = 0f

    override fun start(sink: DiagnosticsFrameSampleSink) {
        stop()
        val keys = registerKeys(sink)
        sampledFrames.set(0L)
        jankyFrames.set(0L)
        droppedCallbacks.set(0)
        lastFrameDurationMs = 0f
        maxFrameDurationMs = 0f

        val activity = activityProvider()
        val refreshHz = resolveDisplayRefreshHz(activity)
        val fallbackBudgetMs = 1_000f / refreshHz
        lastRefreshHz = refreshHz
        lastBudgetMs = fallbackBudgetMs

        val window = activity?.window
        if (window == null) {
            synchronized(lock) {
                activeCapture = ActiveCaptureState(
                    sink = sink,
                    keys = keys,
                    refreshHz = refreshHz,
                    fallbackBudgetMs = fallbackBudgetMs,
                    windowRef = null,
                    listener = null,
                    handlerThread = null,
                )
            }
            return
        }

        // Dedicated HandlerThread keeps Window.OnFrameMetricsAvailableListener callbacks
        // completely off the UI thread so frame telemetry never interferes with 120Hz rendering.
        val thread = HandlerThread(METRICS_THREAD_NAME)
        thread.start()
        val metricsHandler = Handler(thread.looper)

        lateinit var state: ActiveCaptureState
        val listener = Window.OnFrameMetricsAvailableListener { _, frameMetrics, dropCount ->
            val deadlineNs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                frameMetrics.getMetric(FrameMetrics.DEADLINE)
            } else {
                0L
            }
            val vsyncNs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                frameMetrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP)
            } else {
                0L
            }
            recordRawFrameSample(
                state = state,
                monoNanos = if (vsyncNs > 0L) vsyncNs else System.nanoTime(),
                totalDurationNs = frameMetrics.getMetric(FrameMetrics.TOTAL_DURATION),
                deadlineNs = deadlineNs,
                layoutMeasureNs = frameMetrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION),
                drawNs = frameMetrics.getMetric(FrameMetrics.DRAW_DURATION),
                syncNs = frameMetrics.getMetric(FrameMetrics.SYNC_DURATION),
                commandIssueNs = frameMetrics.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION),
                dropCountSinceLastInvocation = dropCount,
            )
        }
        state = ActiveCaptureState(
            sink = sink,
            keys = keys,
            refreshHz = refreshHz,
            fallbackBudgetMs = fallbackBudgetMs,
            windowRef = WeakReference(window),
            listener = listener,
            handlerThread = thread,
        )
        synchronized(lock) {
            activeCapture = state
        }
        registerListenerSafely(window = window, listener = listener, metricsHandler = metricsHandler, state = state)
    }

    override fun stop() {
        val previous = synchronized(lock) {
            val existing = activeCapture
            activeCapture = null
            existing
        } ?: return
        previous.active.set(false)
        val window = previous.windowRef?.get()
        val listener = previous.listener
        val thread = previous.handlerThread
        unregisterListenerAndQuitThread(window = window, listener = listener, handlerThread = thread)
    }

    override suspend fun collectSnapshotJson(
        correlationId: String?,
        maxBytes: Int,
    ): String {
        val dto = FrameTimingSnapshotDto(
            sourceId = SOURCE_ID,
            schemaVersion = SCHEMA_VERSION,
            unitSummary = UNIT_SUMMARY,
            supportedModes = SUPPORTED_MODES,
            costTier = COST_TIER,
            sensitivityLevel = SENSITIVITY_LEVEL,
            active = isActive(),
            correlationId = correlationId,
            displayRefreshHz = lastRefreshHz,
            frameBudgetMs = lastBudgetMs,
            sampledFrames = sampledFrames.get(),
            jankyFrames = jankyFrames.get(),
            metricsCallbacksDropped = droppedCallbacks.get(),
            lastFrameDurationMs = lastFrameDurationMs,
            maxFrameDurationMs = maxFrameDurationMs,
        )
        return AutomationJson.encodeToString(dto)
    }

    internal fun recordRawFrameSample(
        state: ActiveCaptureState,
        monoNanos: Long,
        totalDurationNs: Long,
        deadlineNs: Long,
        layoutMeasureNs: Long,
        drawNs: Long,
        syncNs: Long,
        commandIssueNs: Long,
        dropCountSinceLastInvocation: Int,
    ) {
        if (!state.active.get() || !DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_RENDER_METRICS)) return
        // Record callback drops separately and never conflate dropped callbacks with janky frames.
        if (dropCountSinceLastInvocation > 0) {
            droppedCallbacks.addAndGet(dropCountSinceLastInvocation)
            state.sink.recordMetricsCallbackDropped(dropCountSinceLastInvocation)
        }
        if (totalDurationNs < 0L) return

        val totalMs = totalDurationNs / NANOS_PER_MS
        val budgetMs = if (deadlineNs > 0L) deadlineNs / NANOS_PER_MS else state.fallbackBudgetMs
        val isJanky = totalMs > budgetMs

        sampledFrames.incrementAndGet()
        if (isJanky) jankyFrames.incrementAndGet()
        lastBudgetMs = budgetMs
        lastFrameDurationMs = totalMs
        if (totalMs > maxFrameDurationMs) {
            maxFrameDurationMs = totalMs
        }

        val sink = state.sink
        if (!sink.beginFrame(monoNanos = monoNanos, stepIndex = -1, frameDurationMs = totalMs, janky = isJanky)) {
            return
        }
        val k = state.keys
        sink.putMetric(k.totalDurationMs, totalMs)
        sink.putMetric(k.budgetMs, budgetMs)
        sink.putMetric(k.refreshHz, state.refreshHz)
        if (layoutMeasureNs >= 0L) sink.putMetric(k.layoutMeasureMs, layoutMeasureNs / NANOS_PER_MS)
        if (drawNs >= 0L) sink.putMetric(k.drawMs, drawNs / NANOS_PER_MS)
        if (syncNs >= 0L) sink.putMetric(k.syncMs, syncNs / NANOS_PER_MS)
        if (commandIssueNs >= 0L) sink.putMetric(k.commandIssueMs, commandIssueNs / NANOS_PER_MS)
        sink.commitFrame()
    }

    internal fun registerKeys(sink: DiagnosticsFrameSampleSink): RegisteredMetricKeys =
        RegisteredMetricKeys(
            totalDurationMs = sink.registerMetricKey(METRIC_FRAME_DURATION_MS),
            budgetMs = sink.registerMetricKey(METRIC_FRAME_BUDGET_MS),
            refreshHz = sink.registerMetricKey(METRIC_FRAME_REFRESH_HZ),
            layoutMeasureMs = sink.registerMetricKey(METRIC_FRAME_LAYOUT_MEASURE_MS),
            drawMs = sink.registerMetricKey(METRIC_FRAME_DRAW_MS),
            syncMs = sink.registerMetricKey(METRIC_FRAME_SYNC_MS),
            commandIssueMs = sink.registerMetricKey(METRIC_FRAME_GPU_ISSUE_MS),
        )

    private fun registerListenerSafely(
        window: Window,
        listener: Window.OnFrameMetricsAvailableListener,
        metricsHandler: Handler,
        state: ActiveCaptureState,
    ) {
        val registerAction = Runnable {
            if (!state.active.get()) return@Runnable
            try {
                window.addOnFrameMetricsAvailableListener(listener, metricsHandler)
            } catch (_: IllegalStateException) {
                // Window decor view was already detached before listener registration.
            }
        }
        val mainLooper = Looper.getMainLooper()
        if (mainLooper == null || Looper.myLooper() === mainLooper) {
            registerAction.run()
        } else {
            Handler(mainLooper).post(registerAction)
        }
    }

    private fun unregisterListenerAndQuitThread(
        window: Window?,
        listener: Window.OnFrameMetricsAvailableListener?,
        handlerThread: HandlerThread?,
    ) {
        val cleanupAction = Runnable {
            if (window != null && listener != null) {
                try {
                    window.removeOnFrameMetricsAvailableListener(listener)
                } catch (_: IllegalArgumentException) {
                    // Listener was never attached or already removed by window teardown.
                } catch (_: IllegalStateException) {
                    // Window decor view was already torn down.
                }
            }
            handlerThread?.quitSafely()
        }
        val mainLooper = Looper.getMainLooper()
        if (mainLooper == null || Looper.myLooper() === mainLooper) {
            cleanupAction.run()
        } else {
            val posted = Handler(mainLooper).post(cleanupAction)
            if (!posted) {
                handlerThread?.quitSafely()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveDisplayRefreshHz(activity: Activity?): Float {
        if (activity == null) return DEFAULT_REFRESH_HZ
        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display
        } else {
            activity.windowManager?.defaultDisplay
        }
        val rate = display?.refreshRate ?: DEFAULT_REFRESH_HZ
        return if (rate.isFinite()) rate.coerceIn(MIN_REFRESH_HZ, MAX_REFRESH_HZ) else DEFAULT_REFRESH_HZ
    }

    companion object {
        const val SOURCE_ID: String = "ui.frame_timing"
        const val DOMAIN: String = "render"
        const val SCHEMA_VERSION: Int = 1
        const val UNIT_SUMMARY: String = "ms/hz/count"
        val SUPPORTED_MODES: List<String> = listOf("trace", "shots", "video")
        const val COST_TIER: String = "low"
        const val SENSITIVITY_LEVEL: String = "none"

        const val METRIC_FRAME_DURATION_MS: String = "frame.duration.ms"
        const val METRIC_FRAME_BUDGET_MS: String = "frame.budget.ms"
        const val METRIC_FRAME_REFRESH_HZ: String = "frame.refresh.hz"
        const val METRIC_FRAME_LAYOUT_MEASURE_MS: String = "frame.layout_measure.ms"
        const val METRIC_FRAME_DRAW_MS: String = "frame.draw.ms"
        const val METRIC_FRAME_SYNC_MS: String = "frame.sync.ms"
        const val METRIC_FRAME_GPU_ISSUE_MS: String = "frame.gpu_issue.ms"

        private const val METRICS_THREAD_NAME: String = "weilox-frame-metrics"
        private const val NANOS_PER_MS: Float = 1_000_000f
        private const val DEFAULT_REFRESH_HZ: Float = 60f
        private const val MIN_REFRESH_HZ: Float = 30f
        private const val MAX_REFRESH_HZ: Float = 240f
    }
}
