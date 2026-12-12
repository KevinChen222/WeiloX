package com.amplayer.navidrome.debug

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Debug
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.metrics.performance.JankStats
import com.amplayer.navidrome.debug.motionlab.MotionLabOverlay
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * 120Hz frame budget = 8.33ms (8_333_333 ns).
 */
internal const val FRAME_BUDGET_120HZ_NANOS = 8_333_333L
private const val SAMPLE_INTERVAL_MS = 1_000L

@Immutable
private data class PerfHudSnapshot(
    val lastFrameMs: Float = 0f,
    val maxWindowFrameMs: Float = 0f,
    val totalFrames: Int = 0,
    val jankPercent: Float = 0f,
    val slow120Percent: Float = 0f,
    val totalPssMb: Float = 0f,
    val dalvikPssMb: Float = 0f,
    val nativePssMb: Float = 0f,
    val otherPssMb: Float = 0f,
)

internal class LockFreeFrameAccumulator {
    private val totalFrames = AtomicInteger(0)
    private val jankFrames = AtomicInteger(0)
    private val slow120Frames = AtomicInteger(0)
    private val lastFrameNanos = AtomicLong(0L)
    private val windowMaxFrameNanos = AtomicLong(0L)

    fun record(durationUiNanos: Long, isJank: Boolean) {
        totalFrames.incrementAndGet()
        if (isJank) {
            jankFrames.incrementAndGet()
        }
        if (durationUiNanos > FRAME_BUDGET_120HZ_NANOS) {
            slow120Frames.incrementAndGet()
        }
        lastFrameNanos.set(durationUiNanos)
        // Lock-free max update
        var currentMax = windowMaxFrameNanos.get()
        while (durationUiNanos > currentMax) {
            if (windowMaxFrameNanos.compareAndSet(currentMax, durationUiNanos)) break
            currentMax = windowMaxFrameNanos.get()
        }
    }

    fun snapshotAndResetWindowMax(): FrameSample {
        val total = totalFrames.get()
        val jank = jankFrames.get()
        val slow = slow120Frames.get()
        val lastMs = lastFrameNanos.get() / 1_000_000f
        val maxMs = windowMaxFrameNanos.getAndSet(0L) / 1_000_000f
        return FrameSample(
            totalFrames = total,
            jankPercent = if (total > 0) (jank * 100f) / total else 0f,
            slow120Percent = if (total > 0) (slow * 100f) / total else 0f,
            lastFrameMs = lastMs,
            maxWindowFrameMs = maxMs,
        )
    }

    fun currentTotalFrames(): Int = totalFrames.get()

    fun resetAll() {
        totalFrames.set(0)
        jankFrames.set(0)
        slow120Frames.set(0)
        lastFrameNanos.set(0L)
        windowMaxFrameNanos.set(0L)
    }
}

internal data class FrameSample(
    val totalFrames: Int,
    val jankPercent: Float,
    val slow120Percent: Float,
    val lastFrameMs: Float,
    val maxWindowFrameMs: Float,
)

/**
 * Debug-only floating performance HUD powered by AndroidX [JankStats] and [Debug.MemoryInfo].
 *
 * Frame updates are collected via lock-free atomics and flushed into Compose state at 1Hz so the
 * HUD itself stays well under 0.5% CPU overhead and stops sampling completely when backgrounded.
 */
@Composable
fun DebugPerfHudOverlay(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val window = remember(context) { context.findActivity()?.window }
    val accumulator = remember { LockFreeFrameAccumulator() }

    var snapshot by remember { mutableStateOf(PerfHudSnapshot()) }
    var expanded by remember { mutableStateOf(false) }
    var showLogViewer by remember { mutableStateOf(false) }
    var showMotionLab by remember { mutableStateOf(false) }

    DisposableEffect(window, lifecycleOwner) {
        val jankStats = window?.let { activeWindow ->
            runCatching {
                JankStats.createAndTrack(activeWindow) { frameData ->
                    accumulator.record(
                        durationUiNanos = frameData.frameDurationUiNanos,
                        isJank = frameData.isJank,
                    )
                }
            }.getOrNull()
        }

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> jankStats?.isTrackingEnabled = true
                Lifecycle.Event.ON_STOP -> jankStats?.isTrackingEnabled = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        jankStats?.isTrackingEnabled =
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            jankStats?.isTrackingEnabled = false
        }
    }

    val latestExpanded by rememberUpdatedState(expanded)
    var isAnimatingExpand by remember { mutableStateOf(false) }
    var lastObservedExpanded by remember { mutableStateOf(expanded) }
    LaunchedEffect(expanded) {
        if (expanded != lastObservedExpanded) {
            lastObservedExpanded = expanded
            isAnimatingExpand = true
            delay(320L)
            isAnimatingExpand = false
        }
    }

    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val memInfo = Debug.MemoryInfo()
            var hasSampledOnce = false
            var lastSampledTotalFrames = -1
            var hudInducedFrameAllowance = 0
            while (isActive) {
                val currentTotal = accumulator.currentTotalFrames()
                val frameDelta = currentTotal - lastSampledTotalFrames
                val hasExternalFrameActivity = frameDelta < 0 || frameDelta > hudInducedFrameAllowance
                val shouldSample = !hasSampledOnce || latestExpanded || hasExternalFrameActivity
                if (shouldSample) {
                    val next = withContext(Dispatchers.Default) {
                        Debug.getMemoryInfo(memInfo)
                        val frame = accumulator.snapshotAndResetWindowMax()
                        PerfHudSnapshot(
                            lastFrameMs = frame.lastFrameMs,
                            maxWindowFrameMs = frame.maxWindowFrameMs,
                            totalFrames = frame.totalFrames,
                            jankPercent = frame.jankPercent,
                            slow120Percent = frame.slow120Percent,
                            totalPssMb = memInfo.totalPss / 1024f,
                            dalvikPssMb = memInfo.dalvikPss / 1024f,
                            nativePssMb = memInfo.nativePss / 1024f,
                            otherPssMb = memInfo.otherPss / 1024f,
                        )
                    }
                    hasSampledOnce = true
                    lastSampledTotalFrames = next.totalFrames
                    if (next != snapshot) {
                        snapshot = next
                        hudInducedFrameAllowance = if (latestExpanded) 0 else 1
                    } else {
                        hudInducedFrameAllowance = 0
                    }
                } else {
                    lastSampledTotalFrames = currentTotal
                    hudInducedFrameAllowance = 0
                }
                delay(SAMPLE_INTERVAL_MS)
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(8.dp),
    ) {
        val density = LocalDensity.current
        val maxWidthPx = with(density) { maxWidth.toPx() }
        val maxHeightPx = with(density) { maxHeight.toPx() }
        val expandedPanelWidth = (maxWidth - 8.dp).coerceAtLeast(240.dp).coerceAtMost(324.dp)
        val expandedPanelWidthPx = with(density) { expandedPanelWidth.toPx() }
        val maxScrollBodyHeight = (maxHeight * 0.65f).coerceIn(180.dp, 460.dp)
        val expandedSafeHeightPx = with(density) { (maxScrollBodyHeight + 48.dp).toPx() }
        val initialX = remember(maxWidthPx) {
            ((maxWidthPx - with(density) { 180.dp.toPx() }) / 2f).coerceAtLeast(0f)
        }
        val initialY = remember(density) { with(density) { 44.dp.toPx() } }

        var offsetX by remember(maxWidthPx) { mutableFloatStateOf(initialX) }
        var offsetY by remember(initialY) { mutableFloatStateOf(initialY) }

        val onDragBy: (Float, Float) -> Unit = { dx, dy ->
            val maxDragX = if (expanded) {
                (maxWidthPx - expandedPanelWidthPx).coerceAtLeast(0f)
            } else {
                (maxWidthPx - 120f).coerceAtLeast(0f)
            }
            val maxDragY = if (expanded) {
                (maxHeightPx - 120f).coerceAtLeast(0f)
            } else {
                (maxHeightPx - 80f).coerceAtLeast(0f)
            }
            offsetX = (offsetX + dx).coerceIn(0f, maxDragX)
            offsetY = (offsetY + dy).coerceIn(0f, maxDragY)
        }

        val indicatorColor = when {
            snapshot.slow120Percent >= 5f || snapshot.totalPssMb >= 110f -> Color(0xFFFF453A)
            snapshot.slow120Percent >= 1f || snapshot.totalPssMb >= 85f -> Color(0xFFFFD60A)
            else -> Color(0xFF30D158)
        }

        val containerShape = if (expanded) {
            ContinuousRoundedRectangle(14.dp)
        } else {
            ContinuousCapsule
        }

        val collapsedDragModifier = if (!expanded) {
            Modifier
                .pointerInput(maxWidthPx, maxHeightPx) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onDragBy(dragAmount.x, dragAmount.y)
                    }
                }
                .clickable { expanded = true }
        } else {
            Modifier.width(expandedPanelWidth)
        }

        Box(
            modifier = Modifier
                .offset {
                    val clampedX = if (expanded) {
                        offsetX.coerceIn(0f, (maxWidthPx - expandedPanelWidthPx).coerceAtLeast(0f))
                    } else {
                        offsetX.coerceIn(0f, (maxWidthPx - 120f).coerceAtLeast(0f))
                    }
                    val clampedY = if (expanded) {
                        offsetY.coerceIn(0f, (maxHeightPx - expandedSafeHeightPx).coerceAtLeast(0f))
                    } else {
                        offsetY.coerceIn(0f, (maxHeightPx - 80f).coerceAtLeast(0f))
                    }
                    IntOffset(clampedX.roundToInt(), clampedY.roundToInt())
                }
                .testTag("debug_perf_hud")
                .then(collapsedDragModifier)
                .clip(containerShape)
                .background(Color(0xE0161618), containerShape)
                .border(0.5.dp, Color(0x38FFFFFF), containerShape)
                .then(if (isAnimatingExpand) Modifier.animateContentSize() else Modifier)
                .padding(horizontal = 10.dp, vertical = if (expanded) 8.dp else 6.dp),
        ) {
            if (!expanded) {
                CollapsedHudContent(
                    snapshot = snapshot,
                    indicatorColor = indicatorColor,
                )
            } else {
                ExpandedHudContent(
                    snapshot = snapshot,
                    indicatorColor = indicatorColor,
                    hasCrash = DebugEventRecorder.hasCrashLog(),
                    maxScrollBodyHeight = maxScrollBodyHeight,
                    onCollapse = { expanded = false },
                    onDragHeader = onDragBy,
                    onOpenMotionLab = {
                        expanded = false
                        showMotionLab = true
                    },
                    onOpenLogs = { showLogViewer = true },
                    onReset = {
                        accumulator.resetAll()
                        snapshot = snapshot.copy(
                            totalFrames = 0,
                            jankPercent = 0f,
                            slow120Percent = 0f,
                            lastFrameMs = 0f,
                            maxWindowFrameMs = 0f,
                        )
                    },
                )
            }
        }
    }

    if (showLogViewer) {
        DebugLogViewerDialog(onDismiss = { showLogViewer = false })
    }

    MotionLabOverlay(
        visible = showMotionLab,
        onDismiss = { showMotionLab = false },
    )
}

@Composable
private fun CollapsedHudContent(
    snapshot: PerfHudSnapshot,
    indicatorColor: Color,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .background(indicatorColor, CircleShape),
        )
        HudText(
            text = String.format(
                Locale.US,
                "%.1fms · %.1f%% · %.0fMB",
                snapshot.lastFrameMs,
                snapshot.slow120Percent,
                snapshot.totalPssMb,
            ),
            style = HudMonoStyle,
            color = Color(0xF5FFFFFF),
        )
    }
}

@Composable
private fun ExpandedHudContent(
    snapshot: PerfHudSnapshot,
    indicatorColor: Color,
    hasCrash: Boolean,
    maxScrollBodyHeight: Dp,
    onCollapse: () -> Unit,
    onDragHeader: (Float, Float) -> Unit,
    onOpenMotionLab: () -> Unit,
    onOpenLogs: () -> Unit,
    onReset: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        // Pinned header bar: drag to move expanded HUD, tap title to collapse back to pill.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onDragHeader(dragAmount.x, dragAmount.y)
                    }
                }
                .clickable(onClick = onCollapse),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(indicatorColor, CircleShape),
            )
            HudText(
                text = "PERF HUD · 120Hz (8.33ms)",
                style = HudMonoStyle.copy(fontWeight = FontWeight.SemiBold),
                color = Color(0xFFFB5C74),
                modifier = Modifier.weight(1f),
            )
            HudText(
                text = "LAB",
                style = HudMonoStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                color = Color.White,
                modifier = Modifier
                    .testTag("debug_hud_lab_button")
                    .clip(ContinuousCapsule)
                    .background(Color(0x99FA233B), ContinuousCapsule)
                    .clickable(onClick = onOpenMotionLab)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
            HudText(
                text = if (hasCrash) "CRASH" else "LOGS",
                style = HudMonoStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                color = if (hasCrash) Color.White else Color(0xCCFFFFFF),
                modifier = Modifier
                    .testTag("debug_hud_logs_button")
                    .clip(ContinuousCapsule)
                    .background(
                        if (hasCrash) Color(0xCCFF453A) else Color(0x26FFFFFF),
                        ContinuousCapsule,
                    )
                    .clickable(onClick = onOpenLogs)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
            HudText(
                text = "RESET",
                style = HudMonoStyle.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                color = Color(0xCCFFFFFF),
                modifier = Modifier
                    .clip(ContinuousCapsule)
                    .background(Color(0x26FFFFFF), ContinuousCapsule)
                    .clickable(onClick = onReset)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }

        Column(
            verticalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxScrollBodyHeight)
                .verticalScroll(rememberScrollState()),
        ) {
            Spacer(modifier = Modifier.height(2.dp))
            HudText(
                text = String.format(
                    Locale.US,
                    "Frame  last %.2fms | max %.2fms | n=%d",
                    snapshot.lastFrameMs,
                    snapshot.maxWindowFrameMs,
                    snapshot.totalFrames,
                ),
                style = HudMonoStyle,
                color = Color(0xEBFFFFFF),
            )
            HudText(
                text = String.format(
                    Locale.US,
                    "Slow   >8.33ms %.2f%% | Jank %.2f%%",
                    snapshot.slow120Percent,
                    snapshot.jankPercent,
                ),
                style = HudMonoStyle,
                color = Color(0xEBFFFFFF),
            )
            HudText(
                text = String.format(
                    Locale.US,
                    "PSS    %.1fMB (ART %.1f / Nat %.1f / Oth %.1f)",
                    snapshot.totalPssMb,
                    snapshot.dalvikPssMb,
                    snapshot.nativePssMb,
                    snapshot.otherPssMb,
                ),
                style = HudMonoStyle,
                color = Color(0xCCFFFFFF),
            )
            HudText(
                text = "Guard  FG <110MB · BG <45MB · LeakCanary ON",
                style = HudMonoStyle.copy(fontSize = 9.sp),
                color = Color(0x8CEBEBF5),
            )
        }
    }
}

@Composable
private fun HudText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    BasicText(
        text = text,
        style = style.merge(TextStyle(color = color)),
        modifier = modifier,
    )
}

private val HudMonoStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 10.sp,
    lineHeight = 13.sp,
    fontFeatureSettings = "tnum",
)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
