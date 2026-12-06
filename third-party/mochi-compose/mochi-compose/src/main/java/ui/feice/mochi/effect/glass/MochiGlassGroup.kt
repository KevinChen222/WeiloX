// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.effect.glass

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import ui.feice.mochi.effect.glass.engine.GlassBody
import ui.feice.mochi.effect.glass.engine.GlassDampedSpring
import ui.feice.mochi.effect.glass.engine.GlassMergeBuffer
import ui.feice.mochi.effect.glass.engine.GlassMergeMax
import ui.feice.mochi.effect.glass.engine.rememberGlassGlowState
import ui.feice.mochi.shape.MochiCapsule
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiGlass
import ui.feice.mochi.theme.MochiGraphics
import ui.feice.mochi.theme.MochiGraphicsLevel
import ui.feice.mochi.theme.MochiTheme

/** Spring parameters (angular frequency [omega] in rad/s and [damping] ratio) for [MochiGlassItem]. */
@Immutable
public data class MochiGlassSpring(val omega: Float, val damping: Float) {
    public companion object {
        /** Default position spring for grouped glass items. */
        public val Position: MochiGlassSpring = MochiGlassSpring(omega = 15.0f, damping = 0.78f)

        /** Default size spring for grouped glass items. */
        public val Size: MochiGlassSpring = MochiGlassSpring(omega = 14.0f, damping = 0.78f)
    }
}

/**
 * A single glass element managed by [MochiGlassGroupState].
 *
 * Position and size are animated in local container pixels via damped springs; press feedback
 * applies a subtle responsive swell. Created via [MochiGlassGroupState.item].
 */
@Stable
public class MochiGlassItem internal constructor(
    cornerRadius: Dp?,
    visible: Boolean,
    positionSpring: MochiGlassSpring,
    sizeSpring: MochiGlassSpring,
) {
    /** Corner radius of this glass item; `null` renders a capsule. */
    public var cornerRadius: Dp? by mutableStateOf(cornerRadius)

    /** Whether this item is currently visible; use [MochiGlassGroupState.bloom] or [MochiGlassGroupState.pop] to animate. */
    public var visible: Boolean by mutableStateOf(visible)
        internal set

    /** Target content opacity in `0f..1f`, smoothly interpolated without affecting the glass body. */
    public var dim: Float = 1f
        set(value) {
            if (field != value) {
                field = value
                owner?.let { it.wake++ }
            }
        }

    internal var owner: MochiGlassGroupState? = null

    internal var tx: Float = 0f
    internal var ty: Float = 0f
    internal var w: Float by mutableFloatStateOf(44f)
    internal var h: Float by mutableFloatStateOf(44f)
    internal val px: GlassDampedSpring = GlassDampedSpring(positionSpring.omega, positionSpring.damping)
    internal val py: GlassDampedSpring = GlassDampedSpring(positionSpring.omega, positionSpring.damping)
    internal val pw: GlassDampedSpring = GlassDampedSpring(sizeSpring.omega, sizeSpring.damping)
    internal val ph: GlassDampedSpring = GlassDampedSpring(sizeSpring.omega, sizeSpring.damping)
    internal val press: GlassDampedSpring = GlassDampedSpring(PressSpringOmega, PressSpringDamping, initial = 1f)

    internal var leaving: Boolean = false
    internal var bloomAnim: BloomAnimation? = null
    internal var nudgeAnim: SourceNudgeAnimation? = null
    internal var blurElapsed: Float = -1f
    internal var blurDuration: Float = DefaultBlurDurationSec
    internal var op: Float = -1f

    internal var rw: Float = 0f
    internal var rh: Float = 0f
    internal var opacity: Float = 0f
    internal var blur: Float = 0f

    /** Current animated center in container pixels. */
    public val center: Offset get() = Offset(px.x, py.x)

    /** Current animated size in container pixels (including press scale). */
    public val size: Size get() = Size(rw, rh)

    internal class BloomAnimation(
        var elapsed: Float,
        val duration: Float,
        val sourceX: Float,
        val sourceY: Float,
        val leaving: Boolean,
    )

    internal class SourceNudgeAnimation(
        var elapsed: Float,
        val duration: Float,
        val dirX: Float,
        val dirY: Float,
        val leaving: Boolean,
    )
}

/**
 * State controller for a group of coordinated glass surfaces rendered by [MochiGlassGroup].
 *
 * Drives spring-based positioning, sizing, press feedback, and clean-room parametric bloom/pop
 * choreography under Apache-2.0.
 */
@Stable
public class MochiGlassGroupState {
    internal val items: ArrayList<MochiGlassItem> = ArrayList()
    internal var tick: Int by mutableIntStateOf(0)
    internal var wake: Int by mutableIntStateOf(0)
    internal var pressed: MochiGlassItem? = null
    internal var pressAt: Offset = Offset.Zero
    internal var onPress: ((Offset) -> Unit)? = null
    internal var onRelease: (() -> Unit)? = null

    /** Creates and registers a new glass item in this group. */
    public fun item(
        cornerRadius: Dp? = null,
        visible: Boolean = true,
        positionSpring: MochiGlassSpring = MochiGlassSpring.Position,
        sizeSpring: MochiGlassSpring = MochiGlassSpring.Size,
    ): MochiGlassItem = MochiGlassItem(cornerRadius, visible, positionSpring, sizeSpring).also {
        it.owner = this
        items += it
        wake++
    }

    /** Removes [item] from this group. */
    public fun remove(item: MochiGlassItem) {
        if (pressed === item) {
            item.press.target = 1f
            pressed = null
            onRelease?.invoke()
        }
        if (item.owner === this) {
            item.owner = null
        }
        items -= item
        wake++
    }

    /** Positions [item] at [center] with target [size] in container pixels; set [snap] to bypass springs. */
    public fun place(item: MochiGlassItem, center: Offset, size: Size = Size(item.w, item.h), snap: Boolean = false) {
        item.tx = center.x
        item.ty = center.y
        item.w = size.width
        item.h = size.height
        wake++
        if (item.bloomAnim != null) return
        item.px.target = center.x
        item.py.target = center.y
        item.pw.target = size.width
        item.ph.target = size.height
        if (snap || item.rw == 0f) {
            item.px.snap(center.x)
            item.py.snap(center.y)
            item.pw.snap(size.width)
            item.ph.snap(size.height)
        }
    }

    /** Starts interactive press feedback on [item] at container coordinate [at]. */
    public fun press(item: MochiGlassItem, at: Offset) {
        item.press.omega = PressSpringOmega
        item.press.zeta = PressSpringDamping
        item.press.target = PressScaleTarget
        pressed = item
        pressAt = at
        onPress?.invoke(at)
        wake++
    }

    /** Releases interactive press feedback on [item]. */
    public fun release(item: MochiGlassItem) {
        item.press.omega = ReleaseSpringOmega
        item.press.zeta = ReleaseSpringDamping
        item.press.target = 1f
        if (pressed === item) {
            pressed = null
            onRelease?.invoke()
        }
        wake++
    }

    /**
     * Animates [items] emerging from [source] (`leaving = false`) or collapsing back into [source]
     * (`leaving = true`) with a staggered spring-eased bloom and subtle recoil nudge on [source].
     */
    public suspend fun bloom(source: MochiGlassItem, items: List<MochiGlassItem>, leaving: Boolean) {
        val sx = source.tx
        val sy = source.ty
        val ranked = items.sortedBy { hypot(it.tx - sx, it.ty - sy) }
        var mx = 0f
        var my = 0f
        var totalDuration = 0f
        ranked.forEachIndexed { index, element ->
            val duration = if (leaving) BloomInDurationSec else BloomOutDurationSec
            val stagger = max(0, index - 1) * BloomStaggerSec
            if (!leaving) {
                element.visible = true
                element.px.x = sx
                element.py.x = sy
                element.pw.x = element.w * BloomStartScale
                element.ph.x = element.h * BloomStartScale
            }
            element.leaving = leaving
            element.bloomAnim = MochiGlassItem.BloomAnimation(
                elapsed = -stagger,
                duration = duration,
                sourceX = sx,
                sourceY = sy,
                leaving = leaving,
            )
            element.blurElapsed = 0f
            element.blurDuration = duration * 0.9f
            mx += element.tx - sx
            my += element.ty - sy
            totalDuration = max(totalDuration, duration + stagger)
        }
        val norm = hypot(mx, my).takeIf { it > 0f } ?: 1f
        source.nudgeAnim = MochiGlassItem.SourceNudgeAnimation(
            elapsed = 0f,
            duration = SourceNudgeDurationSec,
            dirX = mx / norm,
            dirY = my / norm,
            leaving = leaving,
        )
        source.blurElapsed = 0f
        source.blurDuration = SourceNudgeDurationSec
        wake++
        delay((totalDuration * 1000f).roundToInt() + 24L)
    }

    /** Shows [item] immediately at its target position, springing in from [offset] and [scale] (or [from]). */
    public fun appear(
        item: MochiGlassItem,
        offset: Offset = Offset.Zero,
        scale: Float = 1f,
        from: Size? = null,
        contentBlur: Float = 0f,
    ) {
        item.visible = true
        item.leaving = false
        item.bloomAnim = null
        item.nudgeAnim = null
        item.px.snap(item.tx)
        item.py.snap(item.ty)
        item.pw.snap(item.w)
        item.ph.snap(item.h)
        item.px.x += offset.x
        item.py.x += offset.y
        item.pw.x = from?.width ?: (item.w * scale)
        item.ph.x = from?.height ?: (item.h * scale)
        if (contentBlur > 0f) {
            item.blurElapsed = 0f
            item.blurDuration = DefaultBlurDurationSec * contentBlur.coerceAtLeast(0.15f)
        }
        wake++
    }

    /** Hides [item] immediately without animation. */
    public fun hide(item: MochiGlassItem) {
        if (pressed === item) {
            item.press.target = 1f
            pressed = null
            onRelease?.invoke()
        }
        item.visible = false
        item.leaving = false
        item.bloomAnim = null
        wake++
    }

    /** Pops [item] in (springing from 55% size) or out (shrinking toward 30% then hiding). */
    public fun pop(item: MochiGlassItem, show: Boolean) {
        if (show) {
            if (!item.visible) {
                item.visible = true
                item.pw.x = item.w * 0.55f
                item.ph.x = item.h * 0.55f
            }
            item.leaving = false
            item.pw.target = item.w
            item.ph.target = item.h
        } else {
            item.leaving = true
            item.pw.target = item.w * 0.3f
            item.ph.target = item.h * 0.3f
        }
        wake++
    }

    internal fun step(dt: Float): Boolean {
        var moving = false
        for (idx in items.indices) {
            val e = items[idx]
            e.px.step(dt)
            e.py.step(dt)
            e.pw.step(dt)
            e.ph.step(dt)
            e.press.step(dt)
            if (!e.px.settled || !e.py.settled || !e.pw.settled || !e.ph.settled || !e.press.settled) {
                moving = true
            }
            e.bloomAnim?.let { anim ->
                moving = true
                anim.elapsed += dt
                val rawT = (anim.elapsed / anim.duration).coerceIn(0f, 1f)
                val posEase = if (anim.leaving) 1f - easeInOutCubic(rawT) else easeOutBackSoft(rawT)
                val scaleEase = if (anim.leaving) {
                    BloomStartScale + (1f - BloomStartScale) * (1f - easeInOutCubic(rawT))
                } else {
                    BloomStartScale + (1f - BloomStartScale) * easeOutBackSoft(rawT)
                }
                e.px.x = anim.sourceX + (e.tx - anim.sourceX) * posEase
                e.py.x = anim.sourceY + (e.ty - anim.sourceY) * posEase
                e.pw.x = e.w * scaleEase
                e.ph.x = e.h * scaleEase
                e.px.v = 0f
                e.py.v = 0f
                e.pw.v = 0f
                e.ph.v = 0f
                if (anim.elapsed >= anim.duration) {
                    e.bloomAnim = null
                    if (anim.leaving) {
                        e.leaving = false
                        e.visible = false
                    }
                    place(e, Offset(e.tx, e.ty), Size(e.w, e.h), snap = true)
                }
            }
            e.nudgeAnim?.let { anim ->
                moving = true
                anim.elapsed += dt
                val u = (anim.elapsed / anim.duration).coerceIn(0f, 1f)
                val pulse = sin(u * PI).toFloat()
                val direction = if (anim.leaving) -1f else 1f
                val displacement = pulse * direction * min(e.w, e.h) * SourceNudgeFraction
                val swell = 1f + pulse * SourceSwellFraction
                e.px.x = e.tx + anim.dirX * displacement
                e.py.x = e.ty + anim.dirY * displacement
                e.pw.x = e.w * swell
                e.ph.x = e.h * swell
                if (anim.elapsed >= anim.duration) {
                    e.nudgeAnim = null
                    place(e, Offset(e.tx, e.ty), Size(e.w, e.h), snap = true)
                }
            }
            if (e.leaving && e.bloomAnim == null && e.pw.x < e.w * 0.36f) {
                e.visible = false
                e.leaving = false
            }
            e.blur = 0f
            if (e.blurElapsed >= 0f) {
                moving = true
                e.blurElapsed += dt
                val u = (e.blurElapsed / max(e.blurDuration, 1e-3f)).coerceIn(0f, 1f)
                e.blur = sin(u * PI).toFloat() * PeakContentBlurDp
                if (e.blurElapsed >= e.blurDuration) {
                    e.blurElapsed = -1f
                    e.blur = 0f
                }
            }
            e.rw = max(0f, e.pw.x * e.press.x)
            e.rh = max(0f, e.ph.x * e.press.x)
            val grow = if (e.w > 0f && e.h > 0f) min(e.pw.x / e.w, e.ph.x / e.h) else 0f
            e.op = if (e.op < 0f) e.dim else e.op + (e.dim - e.op) * (1f - exp(-dt * 14f))
            if (abs(e.op - e.dim) > 1e-3f) moving = true
            e.opacity = if (e.visible) ((grow - 0.45f) / 0.45f).coerceIn(0f, 1f) * e.op else 0f
        }
        tick++
        return moving
    }

    internal fun fillMerge(density: Float, spacing: Float, out: GlassMergeBuffer): Boolean {
        var main: MochiGlassItem? = null
        var visibleCount = 0
        for (i in items.indices) {
            val item = items[i]
            if (item.visible && item.rw > 0.5f && item.rh > 0.5f) {
                if (main == null) main = item
                visibleCount++
            }
        }
        val first = main ?: return false
        fun radius(e: MochiGlassItem): Float {
            val safeW = max(e.w, 1e-3f)
            val safeH = max(e.h, 1e-3f)
            val base = e.cornerRadius?.let { it.value * density } ?: (min(safeW, safeH) / 2f)
            val scale = if (e.w > 0f && e.h > 0f) min(e.rw / safeW, e.rh / safeH) else 1f
            return min(base * scale, min(e.rw, e.rh) / 2f).coerceAtLeast(0f)
        }
        val fhw = first.rw * 0.5f
        val fhh = first.rh * 0.5f
        out.setMain(first.px.x - fhw, first.py.x - fhh, first.px.x + fhw, first.py.x + fhh, radius(first))
        if (visibleCount > 1) {
            var seenFirst = false
            for (i in items.indices) {
                val item = items[i]
                if (!item.visible || item.rw <= 0.5f || item.rh <= 0.5f) continue
                if (!seenFirst) {
                    seenFirst = true
                    continue
                }
                val ihw = item.rw * 0.5f
                val ihh = item.rh * 0.5f
                out.addPartner(item.px.x - ihw, item.py.x - ihh, item.px.x + ihw, item.py.x + ihh, radius(item), spacing)
                if (out.partnerCount >= GlassMergeMax) break
            }
        }
        return true
    }

    internal fun stableRecipeSidePx(): Float? {
        var minSide = Float.MAX_VALUE
        for (i in items.indices) {
            val item = items[i]
            if (item.visible && item.w > 0.5f && item.h > 0.5f) {
                val side = min(item.w, item.h)
                if (side < minSide) minSide = side
            }
        }
        return if (minSide < Float.MAX_VALUE) minSide else null
    }
}

@Composable
public fun rememberMochiGlassGroupState(): MochiGlassGroupState = remember { MochiGlassGroupState() }

/**
 * Renders all visible items in [state] as a coordinated glass surface sampling [backdrop],
 * with each item's content positioned via [Modifier.mochiGlassItem].
 */
@Composable
public fun MochiGlassGroup(
    state: MochiGlassGroupState,
    modifier: Modifier = Modifier,
    material: MochiGlass? = MochiTheme.materials.controlGlass,
    backdrop: MochiBackdrop? = LocalMochiBackdrop.current,
    alpha: () -> Float = { 1f },
    content: @Composable BoxScope.() -> Unit = {},
) {
    val density = LocalDensity.current.density
    val glow = rememberGlassGlowState()
    DisposableEffect(state, glow) {
        val pressHandler: (Offset) -> Unit = { glow.press(it) }
        val releaseHandler: () -> Unit = { glow.release() }
        state.onPress = pressHandler
        state.onRelease = releaseHandler
        onDispose {
            if (state.onPress === pressHandler) state.onPress = null
            if (state.onRelease === releaseHandler) state.onRelease = null
        }
    }
    LaunchedEffect(state) {
        var last = -1L
        while (true) {
            val moving = withFrameNanos { now ->
                val dt = if (last < 0) 0f else ((now - last) / 1e9f).coerceIn(0f, 0.05f)
                last = now
                state.step(dt)
            }
            if (!moving) {
                val w = state.wake
                snapshotFlow { state.wake }.first { it != w }
                last = -1L
            }
        }
    }
    val spacingPx = (material?.spacing?.value ?: 8f) * density
    val source = backdrop?.source
    Box(modifier) {
        if (material != null && source != null && MochiGraphics.level >= MochiGraphicsLevel.High) {
            GlassBody(
                backdrop = source.layer,
                glass = material,
                modifier = Modifier.fillMaxSize(),
                faceBackdrop = source.face,
                alpha = {
                    state.tick
                    var anyVisible = false
                    for (i in state.items.indices) {
                        if (state.items[i].visible) {
                            anyVisible = true
                            break
                        }
                    }
                    if (!anyVisible) 0f else alpha()
                },
                glow = glow,
                recipeSide = {
                    state.tick
                    state.stableRecipeSidePx()
                },
                fillMerge = { out ->
                    state.tick
                    state.fillMerge(density, spacingPx, out)
                },
                content = content,
            )
        } else {
            state.wake
            val color = material?.fallbackColor(MochiTheme.colorScheme.isDark) ?: MochiTheme.colorScheme.surfaceContainer
            for (item in state.items) {
                key(item) {
                    Box(
                        Modifier
                            .mochiGlassItem(state, item, contentOnly = false)
                            .background(color, item.cornerRadius?.let { MochiRoundedRectangle(it) } ?: MochiCapsule),
                    )
                }
            }
            content()
        }
    }
}

/** Positions content on top of [item], following its spring translation, scale, fade, and transition blur. */
public fun Modifier.mochiGlassItem(state: MochiGlassGroupState, item: MochiGlassItem): Modifier =
    mochiGlassItem(state, item, contentOnly = true)

private fun Modifier.mochiGlassItem(state: MochiGlassGroupState, item: MochiGlassItem, contentOnly: Boolean): Modifier =
    this then GlassItemElement(state, item, contentOnly)

private data class GlassItemElement(val state: MochiGlassGroupState, val item: MochiGlassItem, val contentOnly: Boolean) :
    ModifierNodeElement<GlassItemNode>() {
    override fun create(): GlassItemNode = GlassItemNode(state, item, contentOnly)

    override fun update(node: GlassItemNode) {
        if (node.state !== state || node.item !== item || node.contentOnly != contentOnly) {
            node.state = state
            node.item = item
            node.contentOnly = contentOnly
            node.invalidateMeasurement()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "mochiGlassItem"
    }
}

private class GlassItemNode(var state: MochiGlassGroupState, var item: MochiGlassItem, var contentOnly: Boolean) :
    Modifier.Node(),
    LayoutModifierNode {
    private var lastSigma = 0f
    private var cachedBlur: androidx.compose.ui.graphics.RenderEffect? = null

    private val layerBlock: GraphicsLayerScope.() -> Unit = {
        state.tick
        val e = item
        translationX = e.px.x - e.w / 2f
        translationY = e.py.x - e.h / 2f
        scaleX = if (e.w > 0f) e.rw / e.w else 1f
        scaleY = if (e.h > 0f) e.rh / e.h else 1f
        alpha = if (contentOnly) {
            e.opacity
        } else if (e.visible) {
            1f
        } else {
            0f
        }
        transformOrigin = TransformOrigin.Center
        val sigma = e.blur * density * MochiGraphics.blurScale
        renderEffect = if (contentOnly && sigma >= 0.3f && MochiGraphics.blur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (cachedBlur != null && abs(sigma - lastSigma) < 0.5f) {
                cachedBlur
            } else {
                val quantized = (sigma * 2f).roundToInt() * 0.5f
                lastSigma = quantized
                Api31GlassItemBlur.create(quantized.coerceAtLeast(0.5f)).also { cachedBlur = it }
            }
        } else {
            null
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val w = item.w.roundToInt().coerceAtLeast(0)
        val h = item.h.roundToInt().coerceAtLeast(0)
        val p = measurable.measure(Constraints.fixed(w, h))
        return layout(w, h) { p.placeWithLayer(0, 0, layerBlock = layerBlock) }
    }

    override fun onDetach() {
        cachedBlur = null
        lastSigma = 0f
    }
}

@RequiresApi(Build.VERSION_CODES.S)
private object Api31GlassItemBlur {
    fun create(sigma: Float): androidx.compose.ui.graphics.RenderEffect =
        RenderEffect.createBlurEffect(sigma, sigma, Shader.TileMode.DECAL).asComposeRenderEffect()
}

private fun easeInOutCubic(t: Float): Float =
    if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f).let { it * it * it } / 2f

private fun easeOutBackSoft(t: Float): Float {
    val c1 = 0.72f
    val c3 = c1 + 1f
    val u = t - 1f
    return (1f + c3 * u * u * u + c1 * u * u).coerceIn(0f, 1.06f)
}

private const val PressScaleTarget: Float = 1.02f
private const val PressSpringOmega: Float = 24f
private const val PressSpringDamping: Float = 0.65f
private const val ReleaseSpringOmega: Float = 22f
private const val ReleaseSpringDamping: Float = 0.68f
private const val BloomStartScale: Float = 0.25f
private const val BloomOutDurationSec: Float = 0.34f
private const val BloomInDurationSec: Float = 0.26f
private const val BloomStaggerSec: Float = 0.032f
private const val SourceNudgeDurationSec: Float = 0.28f
private const val SourceNudgeFraction: Float = 0.06f
private const val SourceSwellFraction: Float = 0.03f
private const val DefaultBlurDurationSec: Float = 0.28f
private const val PeakContentBlurDp: Float = 4.5f
