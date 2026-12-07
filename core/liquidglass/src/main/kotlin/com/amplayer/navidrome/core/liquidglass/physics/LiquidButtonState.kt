package com.amplayer.navidrome.core.liquidglass.physics

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.effectiveLiquidStiffness
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPhysicsDefaults
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Queries system animator scale (`Settings.Global.ANIMATOR_DURATION_SCALE`) safely so
 * interactive glass deformation & translation scale down gracefully when Reduced Motion is active.
 */
@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
}

/**
 * Reusable interactive physics & highlight controller for Liquid Glass buttons, pills, and icons.
 * Supports:
 * - Zero-lag fingertip highlight on the exact press frame (`awaitFirstDown`).
 * - Continuous fingertip tracking with body-translation compensation.
 * - Soft spring rebound on release/cancel (`dampingRatio = 0.68f, stiffness = 300f`).
 * - Seamless mid-flight re-catch if re-pressed while rebounding (zero jump/snap).
 * - Density-cached [LiquidPhysicsParams] to avoid per-frame allocations in `graphicsLayer`/`DrawScope`.
 */
@Stable
class LiquidButtonState(
    private val scope: CoroutineScope,
    private val motionTimeScaleProvider: () -> Float = { 1.0f },
    private val physicsDefaultsProvider: () -> LiquidPhysicsDefaults = { LiquidPhysicsDefaults.Default },
) {
    private val pressProgressAnim = Animatable(0f)
    private val dragDeltaAnim = Animatable(Offset.Zero, Offset.VectorConverter, Offset.VisibilityThreshold)
    private val highlightPointerAnim = Animatable(Offset.Zero, Offset.VectorConverter, Offset.VisibilityThreshold)
    private val glowDispersionAnim = Animatable(0f)

    private var touchOrigin by mutableStateOf(Offset.Zero)
    private var catchBaseOffset by mutableStateOf(Offset.Zero)
    private var isPressedState by mutableStateOf(false)
    private var isDraggingState by mutableStateOf(false)
    private var lastHighlightX by mutableFloatStateOf(0f)
    private var lastHighlightY by mutableFloatStateOf(0f)

    // Cached density-scaled physics params to avoid per-frame object allocation in draw/layer scopes.
    private var cachedDensity: Float = Float.NaN
    private var cachedDefaults: LiquidPhysicsDefaults? = null
    private var cachedParams: LiquidPhysicsParams = LiquidPhysicsParams.Default

    val pressProgress: Float get() = pressProgressAnim.value
    val dragDelta: Offset get() = dragDeltaAnim.value
    val isPressed: Boolean get() = isPressedState
    val isDragging: Boolean get() = isDraggingState

    private fun pressAttackSpring(): SpringSpec<Float> {
        val physics = physicsDefaultsProvider()
        return spring(
            dampingRatio = physics.pressAttackDamping,
            stiffness = effectiveLiquidStiffness(physics.pressAttackStiffness, motionTimeScaleProvider()),
        )
    }

    private fun reboundFloatSpring(): SpringSpec<Float> {
        val physics = physicsDefaultsProvider()
        return spring(
            dampingRatio = physics.reboundDamping,
            stiffness = effectiveLiquidStiffness(physics.reboundStiffness, motionTimeScaleProvider()),
        )
    }

    private fun reboundOffsetSpring(): SpringSpec<Offset> {
        val physics = physicsDefaultsProvider()
        return spring(
            dampingRatio = physics.reboundDamping,
            stiffness = effectiveLiquidStiffness(physics.reboundStiffness, motionTimeScaleProvider()),
            visibilityThreshold = Offset.VisibilityThreshold,
        )
    }

    private fun catchOffsetSpring(): SpringSpec<Offset> {
        val physics = physicsDefaultsProvider()
        return spring(
            dampingRatio = physics.catchDamping,
            stiffness = effectiveLiquidStiffness(physics.catchStiffness, motionTimeScaleProvider()),
            visibilityThreshold = Offset.VisibilityThreshold,
        )
    }

    private fun glowDispersionSpring(): SpringSpec<Float> {
        val physics = physicsDefaultsProvider()
        return spring(
            dampingRatio = physics.glowDispersionDamping,
            stiffness = effectiveLiquidStiffness(physics.glowDispersionStiffness, motionTimeScaleProvider()),
        )
    }

    private fun resolveCachedParams(density: Density): LiquidPhysicsParams {
        val defaults = physicsDefaultsProvider()
        if (cachedDensity != density.density || cachedDefaults != defaults) {
            cachedDensity = density.density
            cachedDefaults = defaults
            cachedParams = LiquidPhysicsParams.forDensity(density, defaults)
        }
        return cachedParams
    }

    /**
     * Activates press swell & zero-lag fingertip highlight on the exact press frame.
     * Preserves any residual rebound displacement so mid-flight re-catch never snaps.
     */
    fun onPressDown(position: Offset) {
        isPressedState = true
        isDraggingState = false
        touchOrigin = position
        catchBaseOffset = dragDeltaAnim.value
        lastHighlightX = position.x
        lastHighlightY = position.y

        scope.launch {
            highlightPointerAnim.snapTo(position)
            glowDispersionAnim.snapTo(0f)
        }
        scope.launch {
            pressProgressAnim.animateTo(1f, pressAttackSpring())
        }
        if (catchBaseOffset != Offset.Zero) {
            scope.launch {
                dragDeltaAnim.animateTo(Offset.Zero, catchOffsetSpring())
            }
        }
    }

    /**
     * Updates fingertip highlight while still inside touchSlop (before drag lock or scroll yield).
     */
    fun onPressMoveWithinSlop(
        pointerPosition: Offset,
        deltaFromDown: Offset,
    ) {
        lastHighlightX = pointerPosition.x
        lastHighlightY = pointerPosition.y
        scope.launch {
            highlightPointerAnim.snapTo(pointerPosition)
        }
        val microDelta = Offset(deltaFromDown.x * 0.35f, deltaFromDown.y * 0.35f)
        scope.launch {
            dragDeltaAnim.snapTo(catchBaseOffset * 0.5f + microDelta)
        }
    }

    /**
     * Drives continuous directional glass deformation and compensated fingertip highlight tracking
     * once the gesture locks into interactive glass drag.
     */
    fun onDragMove(
        pointerPosition: Offset,
        deltaFromDown: Offset,
        elapsedSinceDownMs: Long,
    ) {
        isDraggingState = true
        lastHighlightX = pointerPosition.x
        lastHighlightY = pointerPosition.y

        val catchBlend = (1f - (elapsedSinceDownMs.toFloat() / 90f)).coerceIn(0f, 1f)
        val blendedDelta = Offset(
            x = catchBaseOffset.x * catchBlend + deltaFromDown.x,
            y = catchBaseOffset.y * catchBlend + deltaFromDown.y,
        )
        scope.launch {
            highlightPointerAnim.snapTo(pointerPosition)
            dragDeltaAnim.snapTo(blendedDelta)
        }
    }

    /**
     * Launches soft spring rebound across press swell, directional deformation, and translation.
     */
    fun onReleaseOrCancel() {
        isPressedState = false
        isDraggingState = false
        catchBaseOffset = Offset.Zero
        scope.launch {
            launch { pressProgressAnim.animateTo(0f, reboundFloatSpring()) }
            launch { dragDeltaAnim.animateTo(Offset.Zero, reboundOffsetSpring()) }
            launch { highlightPointerAnim.animateTo(touchOrigin, reboundOffsetSpring()) }
            launch { glowDispersionAnim.animateTo(1f, glowDispersionSpring()) }
        }
    }

    /**
     * Evaluates the full 4-channel [LiquidDeformation] for the current animation frame.
     * Safe to invoke inside `graphicsLayer`, `layerBlock`, or `DrawScope` with zero recomposition.
     */
    fun currentDeformation(
        size: Size,
        density: Density,
        reducedMotion: Boolean = false,
    ): LiquidDeformation {
        val params = resolveCachedParams(density)
        val delta = dragDeltaAnim.value
        val pointer = if (isPressedState || isDraggingState) {
            Offset(lastHighlightX, lastHighlightY)
        } else {
            highlightPointerAnim.value
        }
        return LiquidTouchMath.computeDeformation(
            widthPx = size.width,
            heightPx = size.height,
            pressProgress = pressProgressAnim.value,
            touchOriginX = pointer.x - delta.x,
            touchOriginY = pointer.y - delta.y,
            pointerX = pointer.x,
            pointerY = pointer.y,
            reducedMotion = reducedMotion,
            params = params,
            glowDispersion = if (isPressedState || isDraggingState) 0f else glowDispersionAnim.value,
        )
    }
}

@Composable
fun rememberLiquidButtonState(): LiquidButtonState {
    val scope = rememberCoroutineScope()
    val motionTimeScale by rememberUpdatedState(LocalLiquidGlassEnvironment.current.motionTimeScale)
    val physicsDefaults by rememberUpdatedState(LocalLiquidGlassTuning.current.physics)
    return remember(scope) {
        LiquidButtonState(
            scope = scope,
            motionTimeScaleProvider = { motionTimeScale },
            physicsDefaultsProvider = { physicsDefaults },
        )
    }
}
