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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
private data class FrameTimingSnapshotDto(
    val sourceId: String, val schemaVersion: Int, val unitSummary: String, val supportedModes: List<String>,
    val costTier: String, val sensitivityLevel: String, val active: Boolean, val correlationId: String? = null,
    val displayRefreshHz: Float = 60f, val frameBudgetMs: Float = 16.667f,
    val sampledFrames: Long = 0L, val jankyFrames: Long = 0L, val metricsCallbacksDropped: Int = 0,
    val lastFrameDurationMs: Float = 0f, val maxFrameDurationMs: Float = 0f,
)

internal typealias FrameMetricsSampleCallback = (
    vsyncNs: Long, totalDurationNs: Long, deadlineNs: Long, layoutMeasureNs: Long,
    drawNs: Long, syncNs: Long, commandIssueNs: Long, dropCount: Int,
) -> Unit

internal interface FrameMetricsRegistrationHandle {
    fun attachOnMain()
    fun unregisterOnMain()
    fun postFlushBarrier(barrier: Runnable): Boolean
    fun isOnMetricsThread(): Boolean
    fun quitSafely()
}

internal interface FrameMetricsTransport {
    fun isMainThread(): Boolean
    fun postToMain(action: Runnable): Boolean
    fun createHandle(activity: Activity?, onSample: FrameMetricsSampleCallback): FrameMetricsRegistrationHandle?
}

internal object AndroidFrameMetricsTransport : FrameMetricsTransport {
    override fun isMainThread(): Boolean {
        val mainLooper = Looper.getMainLooper()
        return mainLooper == null || Looper.myLooper() === mainLooper
    }

    override fun postToMain(action: Runnable): Boolean =
        Looper.getMainLooper()?.let { Handler(it).post(action) } ?: false

    override fun createHandle(activity: Activity?, onSample: FrameMetricsSampleCallback): FrameMetricsRegistrationHandle? {
        val window = activity?.window ?: return null
        // Dedicated HandlerThread keeps Window.OnFrameMetricsAvailableListener callbacks off the UI thread.
        val thread = HandlerThread(METRICS_THREAD_NAME).apply { start() }
        val metricsHandler = Handler(thread.looper)
        val listener = Window.OnFrameMetricsAvailableListener { _, fm, dropCount ->
            val deadlineNs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) fm.getMetric(FrameMetrics.DEADLINE) else 0L
            val vsyncNs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) fm.getMetric(FrameMetrics.VSYNC_TIMESTAMP) else 0L
            onSample(
                vsyncNs, fm.getMetric(FrameMetrics.TOTAL_DURATION), deadlineNs,
                fm.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION), fm.getMetric(FrameMetrics.DRAW_DURATION),
                fm.getMetric(FrameMetrics.SYNC_DURATION), fm.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION), dropCount,
            )
        }
        val windowRef = WeakReference(window)
        return object : FrameMetricsRegistrationHandle {
            override fun attachOnMain() {
                try { windowRef.get()?.addOnFrameMetricsAvailableListener(listener, metricsHandler) } catch (_: IllegalStateException) {}
            }
            override fun unregisterOnMain() {
                try { windowRef.get()?.removeOnFrameMetricsAvailableListener(listener) } catch (_: IllegalArgumentException) {} catch (_: IllegalStateException) {}
            }
            override fun postFlushBarrier(barrier: Runnable): Boolean = metricsHandler.post(barrier)
            override fun isOnMetricsThread(): Boolean = Looper.myLooper() === metricsHandler.looper
            override fun quitSafely() { thread.quitSafely() }
        }
    }

    private const val METRICS_THREAD_NAME: String = "weilox-frame-metrics"
}

@Singleton
class FrameTimingDiagnosticSource internal constructor(
    private val activityProvider: () -> Activity?,
    private val transport: FrameMetricsTransport = AndroidFrameMetricsTransport,
    private val monoClockNanos: () -> Long = System::nanoTime,
    private val registerBarrierTimeoutMs: Long = REGISTER_BARRIER_TIMEOUT_MS,
    private val unregisterBarrierTimeoutMs: Long = UNREGISTER_BARRIER_TIMEOUT_MS,
    private val flushBarrierTimeoutMs: Long = FLUSH_BARRIER_TIMEOUT_MS,
) : DiagnosticsSource, DiagnosticsFrameSourceSampler {

    @Inject
    constructor(lifecycleObserver: AppAutomationLifecycleObserver) : this(activityProvider = lifecycleObserver::currentActivity)

    internal class RegisteredMetricKeys(
        val totalDurationMs: Int, val budgetMs: Int, val refreshHz: Int,
        val layoutMeasureMs: Int, val drawMs: Int, val syncMs: Int, val commandIssueMs: Int,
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
        val stopping: AtomicBoolean = AtomicBoolean(false),
        val handle: FrameMetricsRegistrationHandle? = null,
        val sessionAnchorMonoNanos: Long = 0L,
        val lastCommittedMonoNanos: AtomicLong = AtomicLong(sessionAnchorMonoNanos),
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
    @Volatile private var activeCapture: ActiveCaptureState? = null
    private val sampledFrames = AtomicLong(0L)
    private val jankyFrames = AtomicLong(0L)
    private val droppedCallbacks = AtomicInteger(0)
    @Volatile private var lastRefreshHz: Float = DEFAULT_REFRESH_HZ
    @Volatile private var lastBudgetMs: Float = 1_000f / DEFAULT_REFRESH_HZ
    @Volatile private var lastFrameDurationMs: Float = 0f
    @Volatile private var maxFrameDurationMs: Float = 0f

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
        val anchorMonoNanos = monoClockNanos().coerceAtLeast(1L)

        var stateRef: ActiveCaptureState? = null
        val handle = transport.createHandle(activity) { vsyncNs, totalNs, deadlineNs, layoutNs, drawNs, syncNs, gpuNs, dropCount ->
            val currentState = stateRef ?: return@createHandle
            val normalizedMonoNs = resolveNormalizedMonoNanos(
                rawVsyncNs = vsyncNs,
                nowMonoNanos = monoClockNanos(),
                sessionAnchorMonoNanos = currentState.sessionAnchorMonoNanos,
                lastCommittedMonoNanos = currentState.lastCommittedMonoNanos,
            )
            recordRawFrameSample(
                currentState, normalizedMonoNs, totalNs, deadlineNs, layoutNs, drawNs, syncNs, gpuNs, dropCount,
            )
        }
        val state = ActiveCaptureState(
            sink = sink, keys = keys, refreshHz = refreshHz, fallbackBudgetMs = fallbackBudgetMs,
            windowRef = null, listener = null, handlerThread = null,
            handle = handle, sessionAnchorMonoNanos = anchorMonoNanos,
        )
        stateRef = state
        synchronized(lock) { activeCapture = state }
        if (handle != null) {
            runOnMainWithBarrier(registerBarrierTimeoutMs) {
                if (state.active.get() && !state.stopping.get()) handle.attachOnMain()
            }
        }
    }

    override fun stop() {
        val previous = synchronized(lock) {
            val existing = activeCapture
            activeCapture = null
            existing
        } ?: return
        // Block new registration while keeping active=true until already-queued in-flight callbacks drain.
        previous.stopping.set(true)
        val handle = previous.handle
        if (handle != null) {
            runOnMainWithBarrier(unregisterBarrierTimeoutMs) { handle.unregisterOnMain() }
            flushMetricsQueueWithBarrier(handle)
            previous.active.set(false)
            handle.quitSafely()
        } else {
            val window = previous.windowRef?.get()
            val listener = previous.listener
            if (window != null && listener != null) {
                runOnMainWithBarrier(unregisterBarrierTimeoutMs) {
                    try { window.removeOnFrameMetricsAvailableListener(listener) } catch (_: IllegalArgumentException) {} catch (_: IllegalStateException) {}
                }
            }
            previous.active.set(false)
            previous.handlerThread?.quitSafely()
        }
    }

    override suspend fun collectSnapshotJson(correlationId: String?, maxBytes: Int): String =
        AutomationJson.encodeToString(
            FrameTimingSnapshotDto(
                sourceId = SOURCE_ID, schemaVersion = SCHEMA_VERSION, unitSummary = UNIT_SUMMARY,
                supportedModes = SUPPORTED_MODES, costTier = COST_TIER, sensitivityLevel = SENSITIVITY_LEVEL,
                active = isActive(), correlationId = correlationId, displayRefreshHz = lastRefreshHz,
                frameBudgetMs = lastBudgetMs, sampledFrames = sampledFrames.get(), jankyFrames = jankyFrames.get(),
                metricsCallbacksDropped = droppedCallbacks.get(), lastFrameDurationMs = lastFrameDurationMs,
                maxFrameDurationMs = maxFrameDurationMs,
            ),
        )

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

        val safeMonoNanos = clampToSessionMonotonicAnchor(
            candidateMonoNanos = if (monoNanos > 0L) monoNanos else monoClockNanos().coerceAtLeast(1L),
            sessionAnchorMonoNanos = state.sessionAnchorMonoNanos,
            lastCommittedMonoNanos = state.lastCommittedMonoNanos,
        )
        val totalMs = totalDurationNs / NANOS_PER_MS
        val budgetMs = if (deadlineNs > 0L) deadlineNs / NANOS_PER_MS else state.fallbackBudgetMs
        val isJanky = totalMs > budgetMs

        sampledFrames.incrementAndGet()
        if (isJanky) jankyFrames.incrementAndGet()
        lastBudgetMs = budgetMs
        lastFrameDurationMs = totalMs
        if (totalMs > maxFrameDurationMs) maxFrameDurationMs = totalMs

        val sink = state.sink
        if (!sink.beginFrame(monoNanos = safeMonoNanos, stepIndex = -1, frameDurationMs = totalMs, janky = isJanky)) return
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

    internal fun registerKeys(sink: DiagnosticsFrameSampleSink): RegisteredMetricKeys = RegisteredMetricKeys(
        totalDurationMs = sink.registerMetricKey(METRIC_FRAME_DURATION_MS),
        budgetMs = sink.registerMetricKey(METRIC_FRAME_BUDGET_MS),
        refreshHz = sink.registerMetricKey(METRIC_FRAME_REFRESH_HZ),
        layoutMeasureMs = sink.registerMetricKey(METRIC_FRAME_LAYOUT_MEASURE_MS),
        drawMs = sink.registerMetricKey(METRIC_FRAME_DRAW_MS),
        syncMs = sink.registerMetricKey(METRIC_FRAME_SYNC_MS),
        commandIssueMs = sink.registerMetricKey(METRIC_FRAME_GPU_ISSUE_MS),
    )

    private fun runOnMainWithBarrier(timeoutMs: Long, action: () -> Unit) {
        if (transport.isMainThread()) {
            action()
            return
        }
        val latch = CountDownLatch(1)
        val posted = transport.postToMain(
            Runnable {
                try {
                    action()
                } finally {
                    latch.countDown()
                }
            },
        )
        if (posted) awaitLatchBounded(latch, timeoutMs)
    }

    private fun flushMetricsQueueWithBarrier(handle: FrameMetricsRegistrationHandle) {
        if (handle.isOnMetricsThread()) return
        val latch = CountDownLatch(1)
        if (handle.postFlushBarrier(Runnable { latch.countDown() })) {
            awaitLatchBounded(latch, flushBarrierTimeoutMs)
        }
    }

    private fun awaitLatchBounded(latch: CountDownLatch, timeoutMs: Long) {
        if (timeoutMs <= 0L) return
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveDisplayRefreshHz(activity: Activity?): Float {
        if (activity == null) return DEFAULT_REFRESH_HZ
        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) activity.display else activity.windowManager?.defaultDisplay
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

        const val REGISTER_BARRIER_TIMEOUT_MS: Long = 250L
        const val UNREGISTER_BARRIER_TIMEOUT_MS: Long = 250L
        const val FLUSH_BARRIER_TIMEOUT_MS: Long = 150L
        const val MAX_FUTURE_VSYNC_SKEW_NS: Long = 50_000_000L
        const val MAX_STALE_VSYNC_AGE_NS: Long = 5_000_000_000L

        private const val NANOS_PER_MS: Float = 1_000_000f
        private const val DEFAULT_REFRESH_HZ: Float = 60f
        private const val MIN_REFRESH_HZ: Float = 30f
        private const val MAX_REFRESH_HZ: Float = 240f

        /**
         * Normalizes device `FrameMetrics.VSYNC_TIMESTAMP` against the monotonic clock and session
         * start anchor so invalid (`<= 0`), off-epoch/stale, or slightly pre-anchor VSYNC readings
         * never shift valid action frames into negative relative time or `PRE_SESSION`.
         */
        internal fun resolveNormalizedMonoNanos(
            rawVsyncNs: Long,
            nowMonoNanos: Long,
            sessionAnchorMonoNanos: Long,
            lastCommittedMonoNanos: AtomicLong,
        ): Long {
            val safeNow = nowMonoNanos.coerceAtLeast(1L)
            val candidate = when {
                rawVsyncNs <= 0L -> safeNow
                rawVsyncNs > safeNow + MAX_FUTURE_VSYNC_SKEW_NS -> safeNow
                safeNow > rawVsyncNs && (safeNow - rawVsyncNs) > MAX_STALE_VSYNC_AGE_NS -> safeNow
                else -> rawVsyncNs
            }
            return clampToSessionMonotonicAnchor(candidate, sessionAnchorMonoNanos, lastCommittedMonoNanos)
        }

        internal fun clampToSessionMonotonicAnchor(
            candidateMonoNanos: Long,
            sessionAnchorMonoNanos: Long,
            lastCommittedMonoNanos: AtomicLong,
        ): Long {
            val floorAnchor = if (sessionAnchorMonoNanos > 0L) maxOf(candidateMonoNanos, sessionAnchorMonoNanos) else candidateMonoNanos
            while (true) {
                val prev = lastCommittedMonoNanos.get()
                val monotonic = if (prev > 0L && floorAnchor < prev) prev else floorAnchor
                if (lastCommittedMonoNanos.compareAndSet(prev, monotonic)) return monotonic
            }
        }
    }
}
