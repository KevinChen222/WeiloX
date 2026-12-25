package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropShadow
import com.amplayer.navidrome.core.liquidglass.optics.LiquidGlassExteriorShadowPainter
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Target pre-launch expansion scale at hold completion (`180 / 170 ≈ 1.059`). */
const val LIQUID_MENU_ANTICIPATION_MAX_SCALE: Float = 180f / 170f

/** Normalized hold progress where the highlight wash peaks before recovering toward crisp artwork. */
const val LIQUID_MENU_ANTICIPATION_WASH_PEAK_PROGRESS: Float = 0.32f

private const val ANTICIPATION_ACTIVE_EPSILON: Float = 0.001f
private const val ANTICIPATION_Z_ELEVATION: Float = 8f
private const val LIGHT_WASH_PEAK_ALPHA: Float = 0.28f
private const val DARK_WASH_PEAK_ALPHA: Float = 0.16f
private const val LIGHT_WASH_RESIDUAL_ALPHA: Float = 0.03f
private const val DARK_WASH_RESIDUAL_ALPHA: Float = 0.02f
private const val LIGHT_SHADOW_MAX_ALPHA: Float = 0.24f
private const val DARK_SHADOW_MAX_ALPHA: Float = 0.42f

/**
 * Draw-phase visual channels for staggered long-press pre-launch anticipation.
 *
 * - [highlightWashAlpha] peaks early around `progress ≈ 0.32` and smoothly recovers before launch.
 * - [scale] expands monotonically from `1.0f` to [LIQUID_MENU_ANTICIPATION_MAX_SCALE] with an
 *   ease-out tail and zero inward shrink.
 * - [shadowStrength] deepens early and stabilizes before launch.
 */
@Immutable
data class LiquidMenuAnticipationVisualState(
    val progress: Float,
    val scale: Float,
    val highlightWashAlpha: Float,
    val shadowStrength: Float,
    val shadowRadiusDp: Float,
    val shadowOffsetYDp: Float,
    val zElevation: Float,
)

private fun anticipationSmoothstep(edge0: Float, edge1: Float, x: Float): Float {
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/**
 * Computes staggered wash, monotonic center-pivot scale, and analytical exterior shadow channels
 * from normalized hold progress `progress in [0, 1]`.
 */
fun computeLiquidMenuAnticipationVisualState(
    progress: Float,
    isDarkSurface: Boolean = false,
): LiquidMenuAnticipationVisualState {
    val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    if (p <= ANTICIPATION_ACTIVE_EPSILON) {
        return LiquidMenuAnticipationVisualState(
            progress = 0f,
            scale = 1f,
            highlightWashAlpha = 0f,
            shadowStrength = 0f,
            shadowRadiusDp = 0f,
            shadowOffsetYDp = 0f,
            zElevation = 0f,
        )
    }
    // Strictly monotonic ramp (f'(p) = 3.75 * sqrt(p) * (1 - p) >= 0) with gentle start and ease-out tail.
    val scaleT = (sqrt(p) * p * (2.5f - 1.5f * p)).coerceIn(0f, 1f)
    val scale = 1f + (LIQUID_MENU_ANTICIPATION_MAX_SCALE - 1f) * scaleT

    val peak = LIQUID_MENU_ANTICIPATION_WASH_PEAK_PROGRESS
    val peakAlpha = if (isDarkSurface) DARK_WASH_PEAK_ALPHA else LIGHT_WASH_PEAK_ALPHA
    val residualAlpha = if (isDarkSurface) DARK_WASH_RESIDUAL_ALPHA else LIGHT_WASH_RESIDUAL_ALPHA
    val washAlpha = if (p <= peak) {
        val u = (p / peak).coerceIn(0f, 1f)
        peakAlpha * (u * u * (3f - 2f * u))
    } else {
        val u = ((p - peak) / (1f - peak)).coerceIn(0f, 1f)
        lerp(peakAlpha, residualAlpha, u * u * (3f - 2f * u))
    }

    val shadowStrength = anticipationSmoothstep(0.05f, 0.72f, p)
    return LiquidMenuAnticipationVisualState(
        progress = p,
        scale = scale,
        highlightWashAlpha = washAlpha,
        shadowStrength = shadowStrength,
        shadowRadiusDp = lerp(6f, 20f, shadowStrength),
        shadowOffsetYDp = lerp(2f, 8f, shadowStrength),
        zElevation = ANTICIPATION_Z_ELEVATION,
    )
}

/**
 * Projects a card's resting slot [restingBounds] outward from its center by [scale] so the floating
 * preview opens from the exact lifted geometry while keeping [restingBounds] as its close target.
 */
fun computeAnticipationLiftedBounds(
    restingBounds: Rect,
    scale: Float,
): Rect {
    if (restingBounds.isEmpty || !scale.isFinite() || scale <= 0f) return restingBounds
    val halfW = restingBounds.width * 0.5f * scale
    val halfH = restingBounds.height * 0.5f * scale
    val cx = restingBounds.center.x
    val cy = restingBounds.center.y
    return Rect(left = cx - halfW, top = cy - halfH, right = cx + halfW, bottom = cy + halfH)
}

/**
 * Draw-phase state holder coordinating pre-launch anticipation between a long-press trigger node
 * and the target artwork node without triggering Compose recomposition.
 */
@Stable
class LiquidMenuPressAnticipationState {
    private val progressAnim = Animatable(0f)
    private var animJob: Job? = null

    internal var isFrozenForOpen: Boolean = false
        private set

    val progress: Float
        get() = progressAnim.value

    val currentScale: Float
        get() = computeLiquidMenuAnticipationVisualState(progressAnim.value).scale

    fun beginHold(scope: CoroutineScope, durationMs: Long) {
        animJob?.cancel()
        isFrozenForOpen = false
        val ms = durationMs.coerceAtLeast(1L).toInt()
        animJob = scope.launch {
            progressAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = ms, easing = LinearEasing),
            )
        }
    }

    fun freezeForOpen() {
        animJob?.cancel()
        animJob = null
        isFrozenForOpen = true
    }

    fun snapReset(scope: CoroutineScope) {
        animJob?.cancel()
        isFrozenForOpen = false
        animJob = scope.launch { progressAnim.snapTo(0f) }
    }

    fun stopAnimation() {
        animJob?.cancel()
        animJob = null
        isFrozenForOpen = false
    }

    fun cancel(scope: CoroutineScope) {
        animJob?.cancel()
        isFrozenForOpen = false
        if (progressAnim.value <= ANTICIPATION_ACTIVE_EPSILON) return
        animJob = scope.launch {
            progressAnim.animateTo(
                targetValue = 0f,
                animationSpec = spring(dampingRatio = 0.85f, stiffness = 540f),
            )
        }
    }
}

@Composable
fun rememberLiquidMenuPressAnticipationState(): LiquidMenuPressAnticipationState =
    remember { LiquidMenuPressAnticipationState() }

/**
 * Applies draw-phase-only center-pivot expansion, analytical exterior drop shadow, and staggered
 * highlight wash during long-press anticipation with zero idle `graphicsLayer` overhead and zero
 * sibling layout shift.
 */
fun Modifier.liquidMenuPressAnticipation(
    state: LiquidMenuPressAnticipationState,
    shape: Shape,
    isDarkSurface: Boolean,
): Modifier = this then LiquidMenuPressAnticipationElement(
    state = state,
    shape = shape,
    isDarkSurface = isDarkSurface,
)

private data class LiquidMenuPressAnticipationElement(
    val state: LiquidMenuPressAnticipationState,
    val shape: Shape,
    val isDarkSurface: Boolean,
) : ModifierNodeElement<LiquidMenuPressAnticipationNode>() {
    override fun create(): LiquidMenuPressAnticipationNode =
        LiquidMenuPressAnticipationNode(state = state, shape = shape, isDarkSurface = isDarkSurface)

    override fun update(node: LiquidMenuPressAnticipationNode) {
        node.update(state = state, shape = shape, isDarkSurface = isDarkSurface)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "liquidMenuPressAnticipation"
        properties["isDarkSurface"] = isDarkSurface
    }
}

private class LiquidMenuPressAnticipationNode(
    private var state: LiquidMenuPressAnticipationState,
    private var shape: Shape,
    private var isDarkSurface: Boolean,
) : Modifier.Node(),
    LayoutModifierNode,
    DrawModifierNode {

    private val shadowPainter = LiquidGlassExteriorShadowPainter()

    fun update(
        state: LiquidMenuPressAnticipationState,
        shape: Shape,
        isDarkSurface: Boolean,
    ) {
        val changed = this.state !== state || this.shape != shape || this.isDarkSurface != isDarkSurface
        this.state = state
        this.shape = shape
        this.isDarkSurface = isDarkSurface
        if (changed) {
            invalidatePlacement()
            invalidateDraw()
        }
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            val p = state.progress
            if (p <= ANTICIPATION_ACTIVE_EPSILON) {
                placeable.place(0, 0)
            } else {
                val visual = computeLiquidMenuAnticipationVisualState(p, isDarkSurface)
                placeable.placeWithLayer(0, 0, zIndex = visual.zElevation) {
                    scaleX = visual.scale
                    scaleY = visual.scale
                    transformOrigin = TransformOrigin.Center
                    clip = false
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val p = state.progress
        if (p <= ANTICIPATION_ACTIVE_EPSILON) {
            drawContent()
            return
        }
        val visual = computeLiquidMenuAnticipationVisualState(p, isDarkSurface)
        val maxShadowAlpha = if (isDarkSurface) DARK_SHADOW_MAX_ALPHA else LIGHT_SHADOW_MAX_ALPHA
        val effectiveShadowAlpha = maxShadowAlpha * visual.shadowStrength
        if (effectiveShadowAlpha > 0.002f) {
            shadowPainter.draw(
                drawScope = this,
                shape = shape,
                shadow = LiquidBackdropShadow(
                    radius = visual.shadowRadiusDp.dp,
                    color = Color.Black,
                    alpha = effectiveShadowAlpha,
                    offsetY = visual.shadowOffsetYDp.dp,
                ),
            )
        }
        drawContent()
        if (visual.highlightWashAlpha > 0.002f) {
            val outline: Outline = shape.createOutline(size, layoutDirection, this)
            drawOutline(
                outline = outline,
                color = Color.White,
                alpha = visual.highlightWashAlpha,
            )
        }
    }
}
