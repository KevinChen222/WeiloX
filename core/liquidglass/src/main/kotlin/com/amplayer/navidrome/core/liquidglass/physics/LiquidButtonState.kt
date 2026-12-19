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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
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
    private var hasLiveTouchDelta by mutableStateOf(false)
    private var liveDragX by mutableFloatStateOf(0f)
    private var liveDragY by mutableFloatStateOf(0f)
    private var lastHighlightX by mutableFloatStateOf(0f)
    private var lastHighlightY by mutableFloatStateOf(0f)
    private var catchOffsetJob: Job? = null
    private var gestureEpoch: Int = 0

    // Cached density-scaled physics params to avoid per-frame object allocation in draw/layer scopes.
    private var cachedDensity: Float = Float.NaN
    private var cachedDefaults: LiquidPhysicsDefaults? = null
    private var cachedParams: LiquidPhysicsParams = LiquidPhysicsParams.Default

    // 1-slot per-state deformation memo so layerBlock, foreground graphicsLayer, and onDrawFront
    // share one evaluation per frame and resting draws allocate zero objects.
    private var memoValid: Boolean = false
    private var memoWidthBits: Int = 0
    private var memoHeightBits: Int = 0
    private var memoPressBits: Int = 0
    private var memoDeltaXBits: Int = 0
    private var memoDeltaYBits: Int = 0
    private var memoPointerXBits: Int = 0
    private var memoPointerYBits: Int = 0
    private var memoDispersionBits: Int = 0
    private var memoReducedMotion: Boolean = false
    private var memoParams: LiquidPhysicsParams? = null
    private var memoDeformation: LiquidDeformation = LiquidDeformation.Rest

    val pressProgress: Float get() = pressProgressAnim.value
    val dragDelta: Offset
        get() = if (hasLiveTouchDelta) Offset(liveDragX, liveDragY) else dragDeltaAnim.value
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
        ++gestureEpoch
        catchOffsetJob?.cancel()
        catchOffsetJob = null
        val previousDelta = dragDelta
        isPressedState = true
        isDraggingState = false
        hasLiveTouchDelta = false
        touchOrigin = position
        catchBaseOffset = previousDelta
        lastHighlightX = position.x
        lastHighlightY = position.y

        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (dragDeltaAnim.value != previousDelta) {
                dragDeltaAnim.snapTo(previousDelta)
            }
            highlightPointerAnim.snapTo(position)
            glowDispersionAnim.snapTo(0f)
        }
        scope.launch {
            pressProgressAnim.animateTo(1f, pressAttackSpring())
        }
        if (catchBaseOffset != Offset.Zero) {
            catchOffsetJob = scope.launch {
                dragDeltaAnim.animateTo(Offset.Zero, catchOffsetSpring())
            }
        }
    }

    /**
     * Updates fingertip highlight while still inside touchSlop (before drag lock or scroll yield)
     * without launching per-sample coroutines or acquiring `MutatorMutex`.
     */
    fun onPressMoveWithinSlop(
        pointerPosition: Offset,
        deltaFromDown: Offset,
    ) {
        catchOffsetJob?.cancel()
        catchOffsetJob = null
        lastHighlightX = pointerPosition.x
        lastHighlightY = pointerPosition.y
        liveDragX = catchBaseOffset.x * 0.5f + deltaFromDown.x * 0.35f
        liveDragY = catchBaseOffset.y * 0.5f + deltaFromDown.y * 0.35f
        hasLiveTouchDelta = true
    }

    /**
     * Drives continuous directional glass deformation and compensated fingertip highlight tracking
     * once the gesture locks into interactive glass drag without per-sample coroutine launches.
     */
    fun onDragMove(
        pointerPosition: Offset,
        deltaFromDown: Offset,
        elapsedSinceDownMs: Long,
    ) {
        catchOffsetJob?.cancel()
        catchOffsetJob = null
        isDraggingState = true
        lastHighlightX = pointerPosition.x
        lastHighlightY = pointerPosition.y

        val catchBlend = (1f - (elapsedSinceDownMs.toFloat() / 90f)).coerceIn(0f, 1f)
        liveDragX = catchBaseOffset.x * catchBlend + deltaFromDown.x
        liveDragY = catchBaseOffset.y * catchBlend + deltaFromDown.y
        hasLiveTouchDelta = true
    }

    /**
     * Launches soft spring rebound across press swell, directional deformation, and translation.
     * Snaps `dragDeltaAnim` and `highlightPointerAnim` synchronously via [CoroutineStart.UNDISPATCHED]
     * BEFORE clearing live touch flags so release never flashes to `Offset.Zero` for 1 frame.
     */
    fun onReleaseOrCancel() {
        val releaseEpoch = ++gestureEpoch
        catchOffsetJob?.cancel()
        catchOffsetJob = null
        val shouldSnapLiveDelta = hasLiveTouchDelta
        val snapDelta = Offset(liveDragX, liveDragY)
        val snapPointer = Offset(lastHighlightX, lastHighlightY)
        val releaseOrigin = touchOrigin
        catchBaseOffset = Offset.Zero
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (shouldSnapLiveDelta) {
                dragDeltaAnim.snapTo(snapDelta)
            }
            highlightPointerAnim.snapTo(snapPointer)
            if (gestureEpoch != releaseEpoch) return@launch
            hasLiveTouchDelta = false
            isPressedState = false
            isDraggingState = false
            launch { pressProgressAnim.animateTo(0f, reboundFloatSpring()) }
            launch { dragDeltaAnim.animateTo(Offset.Zero, reboundOffsetSpring()) }
            launch { highlightPointerAnim.animateTo(releaseOrigin, reboundOffsetSpring()) }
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
        val delta = dragDelta
        val activeTouch = isPressedState || isDraggingState || hasLiveTouchDelta
        val pointer = if (activeTouch) {
            Offset(lastHighlightX, lastHighlightY)
        } else {
            highlightPointerAnim.value
        }
        val press = pressProgressAnim.value
        val dispersion = if (activeTouch) 0f else glowDispersionAnim.value
        val wBits = size.width.toRawBits()
        val hBits = size.height.toRawBits()
        val pBits = press.toRawBits()
        val dxBits = delta.x.toRawBits()
        val dyBits = delta.y.toRawBits()
        val pxBits = pointer.x.toRawBits()
        val pyBits = pointer.y.toRawBits()
        val dispBits = dispersion.toRawBits()
        if (
            memoValid &&
            wBits == memoWidthBits &&
            hBits == memoHeightBits &&
            pBits == memoPressBits &&
            dxBits == memoDeltaXBits &&
            dyBits == memoDeltaYBits &&
            pxBits == memoPointerXBits &&
            pyBits == memoPointerYBits &&
            dispBits == memoDispersionBits &&
            reducedMotion == memoReducedMotion &&
            params === memoParams
        ) {
            return memoDeformation
        }
        val computed = LiquidTouchMath.computeDeformation(
            widthPx = size.width,
            heightPx = size.height,
            pressProgress = press,
            touchOriginX = pointer.x - delta.x,
            touchOriginY = pointer.y - delta.y,
            pointerX = pointer.x,
            pointerY = pointer.y,
            reducedMotion = reducedMotion,
            params = params,
            glowDispersion = dispersion,
        )
        memoValid = true
        memoWidthBits = wBits
        memoHeightBits = hBits
        memoPressBits = pBits
        memoDeltaXBits = dxBits
        memoDeltaYBits = dyBits
        memoPointerXBits = pxBits
        memoPointerYBits = pyBits
        memoDispersionBits = dispBits
        memoReducedMotion = reducedMotion
        memoParams = params
        memoDeformation = computed
        return computed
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
