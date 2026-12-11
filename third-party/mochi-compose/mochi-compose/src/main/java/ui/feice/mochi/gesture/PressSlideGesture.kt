// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.gesture

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.withTimeoutOrNull
import ui.feice.mochi.basic.MochiTrigger
import ui.feice.mochi.basic.menu.MochiReopenSuppression

// ───────────────────────── 交互状态 ─────────────────────────

/** 按钮和浮层（两个窗口）共享的指针 / 悬停状态，坐标统一用屏幕坐标 */
@Stable
internal class MochiController {
    var pointer by mutableStateOf<Offset?>(null)
    var touchOnScreen by mutableStateOf(Offset.Zero)
    var hover by mutableIntStateOf(-1)
    var panelOnScreen by mutableStateOf(Rect.Zero)
    var upward by mutableStateOf(false)
    var itemCount = 0
    var itemHeightPx = 1f
    var paddingPx = 0f

    /** 选项上面的说明文字（操作确认的标题）占的高度：手指在它上面不算任何选项 */
    var headerPx = 0f
    var contentReady: () -> Boolean = { false }
    var isItemEnabled: (Int) -> Boolean = { true }

    /** 列表滚动量（像素，越界时带橡皮筋，可能 < 0 或 > maxScroll） */
    var scroll by mutableFloatStateOf(0f)
    var maxScroll = 0f

    /** 从按钮按住滑选中：手指贴近面板上下沿时列表自动滚动 */
    var autoScroll by mutableStateOf(false)

    fun track(p: Offset) {
        pointer = p
        touchOnScreen = p
        hover = hitTest(p)
    }

    private fun hitTest(p: Offset): Int {
        val r = panelOnScreen
        if (r == Rect.Zero || itemCount <= 0 || itemHeightPx <= 0f || !contentReady()) return -1
        if (p.x < r.left || p.x > r.right) return -1
        val y = p.y - r.top - paddingPx - headerPx
        if (y < 0f || y > r.height - paddingPx * 2f - headerPx) return -1
        val idx = ((y + scroll.coerceIn(0f, maxScroll.coerceAtLeast(0f))) / itemHeightPx).toInt().coerceIn(0, itemCount - 1)
        return if (isItemEnabled(idx)) idx else -1
    }
}

internal class MochiCallbacks(
    val isExpanded: () -> Boolean,
    val open: (long: Boolean) -> Unit,
    val close: () -> Unit,
    val select: (Int) -> Unit,
    val pressed: (Boolean) -> Unit,
    val panelPressed: (Boolean) -> Unit,
    /** 长按触发时的轻点：给了就执行它（比如返回按钮的「返回」），不给就是轻点也打开菜单 */
    val tap: (() -> Unit)? = null,
)

internal enum class MochiButtonPreOpenDecision {
    KEEP_HOLDING,
    TAP_ACTIVATE,
    HOLD_OPEN,
    CANCEL_YIELD,
}

internal object MochiButtonGesturePolicy {
    /**
     * Stationary hold window before opening a [MochiTrigger.Press] menu button while pressed.
     * Prevents accidental menu expansion during scroll or swipe gestures while preserving
     * immediate tap-on-release and press-and-hold slide-to-select.
     */
    const val PRESS_TRIGGER_HOLD_DELAY_MS: Long = 280L

    fun resolveHoldDelayMs(trigger: MochiTrigger, longPressTimeoutMs: Long): Long =
        when (trigger) {
            MochiTrigger.Press -> PRESS_TRIGGER_HOLD_DELAY_MS
            MochiTrigger.LongPress -> longPressTimeoutMs.coerceAtLeast(PRESS_TRIGGER_HOLD_DELAY_MS)
        }

    fun shouldConsumeDown(wasOpen: Boolean, isReopenSuppressed: Boolean): Boolean =
        wasOpen || isReopenSuppressed

    fun evaluatePreOpenMove(
        movedDistancePx: Float,
        touchSlopPx: Float,
        isConsumed: Boolean,
    ): MochiButtonPreOpenDecision {
        if (isConsumed) return MochiButtonPreOpenDecision.CANCEL_YIELD
        if (!movedDistancePx.isFinite() || !touchSlopPx.isFinite()) return MochiButtonPreOpenDecision.CANCEL_YIELD
        return if (movedDistancePx > touchSlopPx.coerceAtLeast(0f)) {
            MochiButtonPreOpenDecision.CANCEL_YIELD
        } else {
            MochiButtonPreOpenDecision.KEEP_HOLDING
        }
    }

    fun evaluatePreOpenUp(
        movedDistancePx: Float,
        touchSlopPx: Float,
        isConsumed: Boolean,
    ): MochiButtonPreOpenDecision {
        if (isConsumed) return MochiButtonPreOpenDecision.CANCEL_YIELD
        if (!movedDistancePx.isFinite() || !touchSlopPx.isFinite()) return MochiButtonPreOpenDecision.CANCEL_YIELD
        return if (movedDistancePx <= touchSlopPx.coerceAtLeast(0f)) {
            MochiButtonPreOpenDecision.TAP_ACTIVATE
        } else {
            MochiButtonPreOpenDecision.CANCEL_YIELD
        }
    }

    fun evaluateHoldTimeout(
        movedDistancePx: Float,
        touchSlopPx: Float,
        isConsumed: Boolean,
    ): MochiButtonPreOpenDecision {
        if (isConsumed) return MochiButtonPreOpenDecision.CANCEL_YIELD
        if (!movedDistancePx.isFinite() || !touchSlopPx.isFinite()) return MochiButtonPreOpenDecision.CANCEL_YIELD
        return if (movedDistancePx <= touchSlopPx.coerceAtLeast(0f)) {
            MochiButtonPreOpenDecision.HOLD_OPEN
        } else {
            MochiButtonPreOpenDecision.CANCEL_YIELD
        }
    }
}

/**
 * 按钮上的手势：轻点抬手 / 按住停顿打开 → 不松手滑动选择 → 松手；打开前移动超出滑动阈值直接让给滚动，避免滑屏误触。
 * 真按钮和浮层里的克隆按钮共用，两者在屏幕上位置一样。
 */
internal fun Modifier.mochiButtonGesture(
    trigger: MochiTrigger,
    controller: MochiController,
    topLeftOnScreen: () -> Offset,
    cb: MochiCallbacks,
): Modifier = pointerInput(trigger, controller) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val wasOpen = cb.isExpanded()
        val anchorOrigin = topLeftOnScreen()
        val anchorRect = Rect(
            left = anchorOrigin.x,
            top = anchorOrigin.y,
            right = anchorOrigin.x + size.width.toFloat(),
            bottom = anchorOrigin.y + size.height.toFloat(),
        )
        val suppressed = !wasOpen && MochiReopenSuppression.isSuppressed(anchorRect)
        if (MochiButtonGesturePolicy.shouldConsumeDown(wasOpen = wasOpen, isReopenSuppressed = suppressed)) {
            down.consume()
        }
        if (suppressed) {
            while (true) {
                val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                c.consume()
                if (!c.pressed) break
            }
            return@awaitEachGesture
        }
        if (!wasOpen && down.isConsumed) {
            return@awaitEachGesture
        }
        val slop = viewConfiguration.touchSlop
        controller.touchOnScreen = topLeftOnScreen() + down.position
        var pressActive = true
        cb.pressed(true)
        var opened = false
        var moved = false
        var completed = false
        try {
            if (!wasOpen) {
                val holdDelayMs = MochiButtonGesturePolicy.resolveHoldDelayMs(
                    trigger = trigger,
                    longPressTimeoutMs = viewConfiguration.longPressTimeoutMillis,
                )
                var lastPos = down.position
                var lastConsumed = false
                val outcome = withTimeoutOrNull(holdDelayMs) {
                    var o = MochiButtonPreOpenDecision.CANCEL_YIELD
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val activePressed = event.changes.count { it.pressed }
                        val c = event.changes.firstOrNull { it.id == down.id }
                        if (c == null || activePressed > 1) {
                            o = MochiButtonPreOpenDecision.CANCEL_YIELD
                            break
                        }
                        lastPos = c.position
                        lastConsumed = c.isConsumed
                        val dist = (c.position - down.position).getDistance()
                        controller.touchOnScreen = topLeftOnScreen() + c.position
                        if (!c.pressed) {
                            val upDecision = MochiButtonGesturePolicy.evaluatePreOpenUp(
                                movedDistancePx = dist,
                                touchSlopPx = slop,
                                isConsumed = c.isConsumed,
                            )
                            if (upDecision == MochiButtonPreOpenDecision.TAP_ACTIVATE) {
                                c.consume()
                            }
                            o = upDecision
                            break
                        }
                        val moveDecision = MochiButtonGesturePolicy.evaluatePreOpenMove(
                            movedDistancePx = dist,
                            touchSlopPx = slop,
                            isConsumed = c.isConsumed,
                        )
                        if (moveDecision == MochiButtonPreOpenDecision.CANCEL_YIELD) {
                            o = MochiButtonPreOpenDecision.CANCEL_YIELD
                            break
                        }
                    }
                    o
                } ?: MochiButtonGesturePolicy.evaluateHoldTimeout(
                    movedDistancePx = (lastPos - down.position).getDistance(),
                    touchSlopPx = slop,
                    isConsumed = lastConsumed,
                )
                when (outcome) {
                    MochiButtonPreOpenDecision.HOLD_OPEN -> {
                        cb.open(true)
                        opened = true
                    }

                    // 没按满时长就抬手且未滑动 = 轻点
                    MochiButtonPreOpenDecision.TAP_ACTIVATE -> {
                        pressActive = false
                        cb.pressed(false)
                        val tap = cb.tap
                        if (tap != null) tap() else cb.open(false)
                        completed = true
                        return@awaitEachGesture
                    }

                    // 滑走或已被滚动容器接手，放弃打开
                    MochiButtonPreOpenDecision.CANCEL_YIELD,
                    MochiButtonPreOpenDecision.KEEP_HOLDING,
                    -> {
                        pressActive = false
                        cb.pressed(false)
                        completed = true
                        return@awaitEachGesture
                    }
                }
            }

            while (true) {
                val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                val onScreen = topLeftOnScreen() + c.position
                controller.touchOnScreen = onScreen
                if (!moved && (c.position - down.position).getDistance() > slop) {
                    moved = true
                    controller.autoScroll = true
                }
                // 先真的滑动才开始选：包裹模式下面板盖住按钮，轻点不能误选第一项
                if (moved) controller.track(onScreen)
                c.consume()
                if (!c.pressed) break
            }
            completed = true
        } finally {
            controller.autoScroll = false
            controller.pointer = null
            if (pressActive) {
                pressActive = false
                cb.pressed(false)
            }
            if (!completed) {
                controller.hover = -1
            }
        }

        val h = controller.hover
        when {
            cb.isExpanded() && h >= 0 && moved -> cb.select(h)

            wasOpen && !moved -> {
                controller.hover = -1
                MochiReopenSuppression.recordDismiss(anchorRect)
                cb.close()
            }

            opened && moved -> {
                controller.hover = -1
                cb.close()
            }

            // 拖到外面松手 = 取消
            else -> controller.hover = -1 // 轻点打开后保持打开
        }
    }
}
