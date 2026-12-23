package com.amplayer.navidrome.core.designsystem.fluid

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.designsystem.diagnostics.ArtworkDiagnosticsBridge
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.designsystem.theme.rememberPowerSaveModeState
import com.amplayer.navidrome.core.designsystem.theme.rememberSystemAnimatorScaleState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Immutable Compose wrapper around a software [Bitmap] so passing bitmaps across composable
 * boundaries never produces unstable Compose compiler parameters.
 */
@Immutable
class AmStableBitmap(
    val bitmap: Bitmap,
)

/**
 * Rendering pipeline chosen by Android API level for [FluidArtworkBackground].
 */
@Immutable
enum class FluidRenderPipeline {
    /** Android 13+ (API 33+): AGSL RuntimeShader multi-vortex fluid + 900ms ink crossfade. */
    AGSL_SHADER,

    /** Android 12/12L (API 31-32): dual low-res proportional fluid layers + RenderEffect slow drift. */
    RENDER_EFFECT_DRIFT,

    /** Android 10-11 (API 29-30): 4-anchor HCT radial gradient mesh + 900ms color crossfade. */
    RADIAL_GRADIENT,
}

/**
 * Low-overhead Light/Dark/OLED-aware proportional fluid artwork background:
 * - **API 33+ (Android 13+)**: AGSL `RuntimeShader` sampling two 48x48 proportional fluid textures
 *   (`uOldTex` -> `uNewTex`) with 900ms ink crossfade, multi-vortex UV domain warping, theme-aware
 *   luminance guard, and sub-LSB dithering.
 * - **API 31-32**: dual 48x48 proportional fluid layers with hardware `RenderEffect` and slow drift.
 * - **API 29-30**: 4-anchor HCT radial gradient mesh with smooth 900ms track crossfade.
 *
 * Frame stepping is strictly throttled and automatically suspends to 0% CPU whenever collapsed,
 * paused, backgrounded, power-saving, or when system animations are disabled (`MotionDurationScale == 0f`).
 */
@Composable
fun FluidArtworkBackground(
    palette: ArtworkPalette,
    modifier: Modifier = Modifier,
    coverArtId: String = palette.coverArtId,
    isPlaying: Boolean = false,
    isExpanded: Boolean = true,
    isDarkTheme: Boolean = palette.isDarkTheme,
    isOledMode: Boolean = palette.isOledMode,
    darkenBoost: Float = 0f,
    isPausedByModal: Boolean = false,
    artworkBitmap: AmStableBitmap? = null,
    cacheFramesAcrossHighRefresh: Boolean = false,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    val isLifecycleStarted = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val systemAnimatorScale by rememberSystemAnimatorScaleState(context)
    val isPowerSaveMode by rememberPowerSaveModeState(context)
    val pipeline = remember { FluidArtworkProcessor.selectFluidPipeline(Build.VERSION.SDK_INT) }
    val effectiveDark = isDarkTheme || isOledMode

    val timeSeconds = remember { mutableFloatStateOf(0f) }
    val crossfade = remember { Animatable(1f) }

    var prevPalette by remember { mutableStateOf(palette) }
    var currPalette by remember { mutableStateOf(palette) }

    val initialArtworkBmp = artworkBitmap?.bitmap?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
    val initialTextureKey = FluidArtworkProcessor.buildTextureCacheKey(
        palette = palette,
        isDarkTheme = effectiveDark,
        isOledMode = isOledMode,
        hasArtworkBitmap = initialArtworkBmp != null,
        bitmapIdentity = FluidArtworkProcessor.bitmapIdentity(initialArtworkBmp),
    )

    // Synchronously resolve Frame 0 texture from the pre-warmed LRU cache (or synthesize the tiny
    // 48x48 cover-derived/proportional fluid texture in <0.2ms) so Frame 0 renders with ZERO flash.
    val initialTex = remember {
        if (pipeline == FluidRenderPipeline.RADIAL_GRADIENT) {
            null
        } else {
            val syncBmp = FluidArtworkProcessor.getCachedTexture(initialTextureKey)
                ?: FluidArtworkProcessor.prewarmTexture(
                    cacheKey = initialTextureKey,
                    palette = palette,
                    artworkBitmap = initialArtworkBmp,
                )
            AmStableBitmap(syncBmp)
        }
    }

    var oldTexture by remember { mutableStateOf(initialTex) }
    var newTexture by remember { mutableStateOf(initialTex) }
    var lastAppliedPalette by remember { mutableStateOf<ArtworkPalette?>(palette) }
    var lastAppliedBitmap by remember { mutableStateOf<AmStableBitmap?>(artworkBitmap) }
    var lastAppliedDark by remember { mutableStateOf<Boolean?>(effectiveDark) }
    var lastAppliedOled by remember { mutableStateOf<Boolean?>(isOledMode) }

    // Prepare 48x48 cover-derived fluid texture on palette/bitmap/theme change + 900ms ink crossfade
    LaunchedEffect(palette, artworkBitmap, effectiveDark, isOledMode) {
        val sameVisualSource = newTexture != null &&
            palette == lastAppliedPalette &&
            artworkBitmap == lastAppliedBitmap &&
            effectiveDark == lastAppliedDark &&
            isOledMode == lastAppliedOled
        if (sameVisualSource) {
            return@LaunchedEffect
        }

        val currentProgress = crossfade.value.coerceIn(0f, 1f)
        val currentOldTex = oldTexture?.bitmap
        val currentNewTex = newTexture?.bitmap
        val validArtworkBmp = artworkBitmap?.bitmap?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
        val textureKey = FluidArtworkProcessor.buildTextureCacheKey(
            palette = palette,
            isDarkTheme = effectiveDark,
            isOledMode = isOledMode,
            hasArtworkBitmap = validArtworkBmp != null,
            bitmapIdentity = FluidArtworkProcessor.bitmapIdentity(validArtworkBmp),
        )

        val (prepared, blendedOld) = if (pipeline != FluidRenderPipeline.RADIAL_GRADIENT) {
            val cachedNext = FluidArtworkProcessor.getCachedTexture(textureKey)
            withContext(Dispatchers.Default) {
                val nextBmp = cachedNext ?: FluidArtworkProcessor.prewarmTexture(
                    cacheKey = textureKey,
                    palette = palette,
                    artworkBitmap = validArtworkBmp,
                )
                val startBmp = when {
                    currentNewTex == null -> nextBmp
                    currentOldTex != null && currentProgress in 0.01f..0.99f -> {
                        FluidArtworkProcessor.blendTextureBitmaps(
                            oldTexture = currentOldTex,
                            newTexture = currentNewTex,
                            fraction = currentProgress,
                        )
                    }
                    else -> currentNewTex
                }
                AmStableBitmap(nextBmp) to AmStableBitmap(startBmp)
            }
        } else {
            null to null
        }

        val hadPrevious = lastAppliedPalette != null
        val startPalette = if (hadPrevious && currentProgress in 0.01f..0.99f) {
            FluidArtworkProcessor.interpolatePaletteAnchors(prevPalette, currPalette, currentProgress)
        } else {
            currPalette
        }

        prevPalette = startPalette
        currPalette = palette
        if (prepared != null && blendedOld != null) {
            oldTexture = blendedOld
            newTexture = prepared
        }
        lastAppliedPalette = palette
        lastAppliedBitmap = artworkBitmap
        lastAppliedDark = effectiveDark
        lastAppliedOled = isOledMode
        if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_FLUID)) ArtworkDiagnosticsBridge.recordFluidPipelineState(pipeline.name.lowercase(), crossfade.value, (palette.fluidAnchors.firstOrNull() ?: Color.Transparent).toArgb(), coverArtId)

        val motionScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        if (!hadPrevious || motionScale <= 0f || systemAnimatorScale <= 0f) {
            crossfade.snapTo(1f)
        } else {
            crossfade.snapTo(0f)
            crossfade.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = FluidArtworkProcessor.CROSSFADE_DURATION_MS,
                    easing = FastOutSlowInEasing,
                ),
            )
        }
        if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_FLUID)) ArtworkDiagnosticsBridge.recordFluidPipelineState(pipeline.name.lowercase(), crossfade.value, (palette.fluidAnchors.firstOrNull() ?: Color.Transparent).toArgb(), coverArtId)
    }

    // Smooth 60fps fluid clock with zero-idle gating (pauses automatically behind modals/menus).
    // Intentionally excludes darkenBoost from keys so Controls <-> Lyrics spring transitions
    // never cancel/restart the clock mid-motion.
    LaunchedEffect(
        isExpanded,
        isPlaying,
        isLifecycleStarted,
        isPausedByModal,
        systemAnimatorScale,
        isPowerSaveMode,
    ) {
        val motionScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        if (!FluidArtworkProcessor.shouldRunFluidClock(
                isExpanded = isExpanded,
                isPlaying = isPlaying,
                isLifecycleStarted = isLifecycleStarted,
                motionDurationScale = motionScale,
                systemAnimatorScale = systemAnimatorScale,
                isPowerSaveMode = isPowerSaveMode,
                isPausedByModal = isPausedByModal,
            )
        ) return@LaunchedEffect

        val frameIntervalNanos = FluidArtworkProcessor.computeFrameIntervalNanos()
        val displayRefreshRateHz = runSuspendCatching { view.display?.refreshRate ?: 60f }.getOrDefault(60f)
        val postStepSleepMs = FluidArtworkProcessor.computePostStepSleepMillis(displayRefreshRateHz)
        var lastStepNanos = 0L
        while (true) {
            val liveScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
            if (liveScale <= 0f) return@LaunchedEffect
            var stepped = false
            withFrameNanos { frameNanos ->
                if (lastStepNanos == 0L) {
                    lastStepNanos = frameNanos
                    stepped = true
                    return@withFrameNanos
                }
                val deltaNanos = frameNanos - lastStepNanos
                if (FluidArtworkProcessor.shouldStepFluidFrame(deltaNanos, frameIntervalNanos)) {
                    lastStepNanos = frameNanos
                    val deltaSec = (deltaNanos / 1_000_000_000f).coerceAtMost(0.1f)
                    timeSeconds.floatValue = (timeSeconds.floatValue + deltaSec) % 3600f
                    stepped = true
                }
            }
            if (stepped && postStepSleepMs > 0L) {
                delay(postStepSleepMs)
            }
        }
    }

    val effectiveDarken = FluidArtworkProcessor.computeEffectiveDarken(
        isDarkTheme = effectiveDark,
        isOledMode = isOledMode,
        darkenBoost = darkenBoost,
    )
    val fallbackColor = palette.fluidAnchors.firstOrNull()
        ?: if (effectiveDark) Color(0xFF141418) else Color(0xFF5D6570)

    when (pipeline) {
        FluidRenderPipeline.AGSL_SHADER -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                AgslFluidCanvas(
                    prevPalette = prevPalette,
                    currPalette = currPalette,
                    oldTexture = oldTexture,
                    newTexture = newTexture,
                    fallbackColor = fallbackColor,
                    timeProvider = { timeSeconds.floatValue },
                    crossfadeProvider = { crossfade.value },
                    darkenFactor = effectiveDarken,
                    cacheFramesAcrossHighRefresh = cacheFramesAcrossHighRefresh,
                    modifier = modifier,
                )
            }
        }

        FluidRenderPipeline.RENDER_EFFECT_DRIFT -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                RenderEffectDriftCanvas(
                    oldTexture = oldTexture,
                    newTexture = newTexture,
                    fallbackColor = fallbackColor,
                    timeProvider = { timeSeconds.floatValue },
                    crossfadeProvider = { crossfade.value },
                    darkenFactor = effectiveDarken,
                    modifier = modifier,
                )
            }
        }

        FluidRenderPipeline.RADIAL_GRADIENT -> {
            RadialGradientFluidCanvas(
                prevPalette = prevPalette,
                currPalette = currPalette,
                timeProvider = { timeSeconds.floatValue },
                crossfadeProvider = { crossfade.value },
                darkenFactor = effectiveDarken,
                modifier = modifier,
            )
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun AgslFluidCanvas(
    prevPalette: ArtworkPalette,
    currPalette: ArtworkPalette,
    oldTexture: AmStableBitmap?,
    newTexture: AmStableBitmap?,
    fallbackColor: Color,
    timeProvider: () -> Float,
    crossfadeProvider: () -> Float,
    darkenFactor: Float,
    cacheFramesAcrossHighRefresh: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val shader = remember {
        runCatching { RuntimeShader(AGSL_FLUID_SHADER_SRC) }.getOrNull()
    }
    if (shader == null) {
        RenderEffectDriftCanvas(
            oldTexture = oldTexture,
            newTexture = newTexture,
            fallbackColor = fallbackColor,
            timeProvider = timeProvider,
            crossfadeProvider = crossfadeProvider,
            darkenFactor = darkenFactor,
            modifier = modifier,
        )
        return
    }
    val oldShader = remember(oldTexture) {
        oldTexture?.bitmap?.let {
            BitmapShader(it, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR).apply {
                filterMode = BitmapShader.FILTER_MODE_LINEAR
            }
        }
    }
    val newShader = remember(newTexture) {
        newTexture?.bitmap?.let {
            BitmapShader(it, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR).apply {
                filterMode = BitmapShader.FILTER_MODE_LINEAR
            }
        }
    }
    val nativePaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    }
    val offscreenFluidLayer = if (cacheFramesAcrossHighRefresh) {
        rememberGraphicsLayer().apply {
            compositingStrategy = LayerCompositingStrategy.Offscreen
        }
    } else {
        null
    }
    val renderCacheState = remember { AgslFluidOffscreenCacheState() }
    if (offscreenFluidLayer == null) {
        renderCacheState.invalidate()
    }
    val uniformCache = remember(shader) { AgslFluidShaderUniformCache() }

    val prevC0 = prevPalette.fluidAnchors.getOrElse(0) { fallbackColor }
    val prevC1 = prevPalette.fluidAnchors.getOrElse(1) { prevC0 }
    val prevC2 = prevPalette.fluidAnchors.getOrElse(2) { prevC0 }
    val prevC3 = prevPalette.fluidAnchors.getOrElse(3) { prevC1 }
    val currC0 = currPalette.fluidAnchors.getOrElse(0) { fallbackColor }
    val currC1 = currPalette.fluidAnchors.getOrElse(1) { currC0 }
    val currC2 = currPalette.fluidAnchors.getOrElse(2) { currC0 }
    val currC3 = currPalette.fluidAnchors.getOrElse(3) { currC1 }

    val prevW0 = prevPalette.fluidWeights.getOrElse(0) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[0] }
    val prevW1 = prevPalette.fluidWeights.getOrElse(1) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[1] }
    val prevW2 = prevPalette.fluidWeights.getOrElse(2) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[2] }
    val prevW3 = prevPalette.fluidWeights.getOrElse(3) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[3] }
    val currW0 = currPalette.fluidWeights.getOrElse(0) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[0] }
    val currW1 = currPalette.fluidWeights.getOrElse(1) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[1] }
    val currW2 = currPalette.fluidWeights.getOrElse(2) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[2] }
    val currW3 = currPalette.fluidWeights.getOrElse(3) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[3] }

    val baseGain = (1.36f - darkenFactor * 0.74f).coerceIn(0.66f, 1.32f)
    val lumaCeiling = (0.53f - darkenFactor * 0.34f).coerceIn(0.36f, 0.53f)
    val kneeStart = lumaCeiling * 0.78f
    val kneeInvSpan = 1f / max(lumaCeiling - kneeStart, 0.01f)
    val radialStrength = (0.10f + darkenFactor * 0.16f).coerceIn(0.10f, 0.18f)
    val bottomStrength = (0.32f + darkenFactor * 0.62f).coerceIn(0.32f, 0.46f)
    val staticSourceSignature = remember(
        prevPalette,
        currPalette,
        oldShader,
        newShader,
        darkenFactor,
    ) {
        var h = prevPalette.hashCode()
        h = 31 * h + currPalette.hashCode()
        h = 31 * h + System.identityHashCode(oldShader)
        h = 31 * h + System.identityHashCode(newShader)
        h = 31 * h + darkenFactor.toRawBits()
        h
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(fallbackColor),
    ) {
        val sNew = newShader ?: return@Canvas
        val sOld = oldShader ?: sNew
        if (size.width <= 0f || size.height <= 0f) return@Canvas

        val cf = crossfadeProvider().coerceIn(0f, 1f)
        val t = timeProvider()
        val widthPx = size.width.roundToInt().coerceAtLeast(1)
        val heightPx = size.height.roundToInt().coerceAtLeast(1)
        val activeOffscreenLayer = offscreenFluidLayer?.takeIf {
            cacheFramesAcrossHighRefresh && !it.isReleased
        }

        fun configureShaderUniforms() {
            val widthBits = size.width.toRawBits()
            val heightBits = size.height.toRawBits()
            val cfBits = cf.toRawBits()
            val darkenBits = darkenFactor.toRawBits()

            if (
                !uniformCache.matchesStaticInputs(
                    prevPalette = prevPalette,
                    currPalette = currPalette,
                    fallbackColorValue = fallbackColor.value,
                    oldShader = sOld,
                    newShader = sNew,
                    darkenBits = darkenBits,
                    widthBits = widthBits,
                    heightBits = heightBits,
                    crossfadeBits = cfBits,
                )
            ) {
                val c0 = OklabColorMath.lerpSrgbViaOklab(prevC0, currC0, cf)
                val c1 = OklabColorMath.lerpSrgbViaOklab(prevC1, currC1, cf)
                val c2 = OklabColorMath.lerpSrgbViaOklab(prevC2, currC2, cf)
                val c3 = OklabColorMath.lerpSrgbViaOklab(prevC3, currC3, cf)

                val rawW0 = max(lerpFloat(prevW0, currW0, cf), 0.08f)
                val rawW1 = max(lerpFloat(prevW1, currW1, cf), 0.08f)
                val rawW2 = max(lerpFloat(prevW2, currW2, cf), 0.08f)
                val rawW3 = max(lerpFloat(prevW3, currW3, cf), 0.08f)
                val wInvSum = 1f / max(rawW0 + rawW1 + rawW2 + rawW3, 0.001f)
                val wn0 = rawW0 * wInvSum
                val wn1 = rawW1 * wInvSum
                val wn2 = rawW2 * wInvSum
                val wn3 = rawW3 * wInvSum

                val sigma0 = 0.19f + wn0 * 0.12f
                val sigma1 = 0.18f + wn1 * 0.11f
                val sigma2 = 0.18f + wn2 * 0.11f
                val sigma3 = 0.20f + wn3 * 0.11f
                val decay0 = LOG2_E / max(2f * sigma0 * sigma0, 0.015f)
                val decay1 = LOG2_E / max(2f * sigma1 * sigma1, 0.015f)
                val decay2 = LOG2_E / max(2f * sigma2 * sigma2, 0.015f)
                val decay3 = LOG2_E / max(2f * sigma3 * sigma3, 0.015f)

                val aspect = (size.width / size.height).coerceIn(0.42f, 2.40f)
                val aspectMix = lerpFloat(1f, aspect, 0.28f)
                val hiBase = OklabColorMath.lerpSrgbViaOklab(c0, c1, 0.32f)
                val hiLuma = 0.2126f * hiBase.red + 0.7152f * hiBase.green + 0.0722f * hiBase.blue
                val colorLo = OklabColorMath.lerpSrgbViaOklab(c3, c0, 0.22f)

                shader.setFloatUniform("uInvResolution", 1f / size.width, 1f / size.height)
                shader.setFloatUniform("uCrossfade", cf)
                shader.setFloatUniform("uLobeWeights", 0.65f + wn0 * 1.10f, 0.58f + wn1 * 1.05f, 0.52f + wn2 * 1.00f, 0.50f + wn3 * 0.90f)
                shader.setFloatUniform("uLobeDecays", decay0, decay1, decay2, decay3)
                shader.setFloatUniform("uHiLoParams", LOBE_DECAY_HI, 0.48f, LOBE_DECAY_LO, 0.46f)
                shader.setFloatUniform("uColor0", c0.red, c0.green, c0.blue)
                shader.setFloatUniform("uColor1", c1.red, c1.green, c1.blue)
                shader.setFloatUniform("uColor2", c2.red, c2.green, c2.blue)
                shader.setFloatUniform("uColor3", c3.red, c3.green, c3.blue)
                shader.setFloatUniform("uColorLo", colorLo.red * 0.48f, colorLo.green * 0.48f, colorLo.blue * 0.48f)
                shader.setFloatUniform("uToneParams", baseGain, lumaCeiling, kneeStart, kneeInvSpan)
                shader.setFloatUniform("uVignetteParams", radialStrength, bottomStrength)
                shader.setInputShader("uOldTex", sOld)
                shader.setInputShader("uNewTex", sNew)

                uniformCache.recordStaticInputs(
                    prevPalette = prevPalette,
                    currPalette = currPalette,
                    fallbackColorValue = fallbackColor.value,
                    oldShader = sOld,
                    newShader = sNew,
                    darkenBits = darkenBits,
                    widthBits = widthBits,
                    heightBits = heightBits,
                    crossfadeBits = cfBits,
                    aspectMix = aspectMix,
                    hiBaseRed = hiBase.red,
                    hiBaseGreen = hiBase.green,
                    hiBaseBlue = hiBase.blue,
                    hiLuma = hiLuma,
                )
            }

            val rotAngle = t * 0.24f
            val breath = 1f + 0.08f * sin(t * 0.46f + 0.7f)
            val hiScale = 1.38f * breath
            val hiLuma = uniformCache.hiLuma
            val colorHiR = (lerpFloat(hiLuma, uniformCache.hiBaseRed, 1.28f) * hiScale).coerceIn(0f, 1f)
            val colorHiG = (lerpFloat(hiLuma, uniformCache.hiBaseGreen, 1.28f) * hiScale).coerceIn(0f, 1f)
            val colorHiB = (lerpFloat(hiLuma, uniformCache.hiBaseBlue, 1.28f) * hiScale).coerceIn(0f, 1f)

            shader.setFloatUniform(
                "uCoverXform",
                cos(rotAngle),
                sin(rotAngle),
                0.24f * sin(t * 0.33f + 0.3f),
                0.22f * cos(t * 0.29f + 1.1f),
            )
            shader.setFloatUniform(
                "uWarp1Phases",
                wrapPhaseRadians(t * 0.42f),
                wrapPhaseRadians(-t * 0.34f),
                wrapPhaseRadians(t * 0.38f),
                wrapPhaseRadians(t * 0.31f),
            )
            shader.setFloatUniform(
                "uWarp2Phases",
                wrapPhaseRadians(-t * 0.48f + 1.25f),
                wrapPhaseRadians(t * 0.36f),
                wrapPhaseRadians(t * 0.44f + 2.35f),
                wrapPhaseRadians(-t * 0.33f),
            )
            shader.setFloatUniform("uRibbonPhase", wrapPhaseRadians(t * 0.44f), uniformCache.aspectMix)
            shader.setFloatUniform(
                "uPos01",
                0.24f + 0.25f * sin(t * 0.36f + 0.4f),
                -0.06f + 0.26f * cos(t * 0.32f + 0.9f),
                -0.26f + 0.26f * cos(t * 0.34f + 1.8f),
                0.10f + 0.28f * sin(t * 0.39f + 0.5f),
            )
            shader.setFloatUniform(
                "uPos23",
                0.08f + 0.30f * sin(t * 0.31f + 3.1f),
                -0.38f + 0.22f * cos(t * 0.37f + 2.2f),
                -0.14f + 0.28f * cos(t * 0.30f + 4.4f),
                0.36f + 0.22f * sin(t * 0.35f + 1.7f),
            )
            shader.setFloatUniform(
                "uPosHiLo",
                0.16f + 0.30f * cos(t * 0.44f + 2.6f),
                -0.18f + 0.26f * sin(t * 0.38f + 3.7f),
                0.18f + 0.26f * sin(t * 0.29f + 5.1f),
                0.40f + 0.20f * cos(t * 0.33f + 0.8f),
            )
            shader.setFloatUniform("uColorHi", colorHiR, colorHiG, colorHiB)
        }

        if (activeOffscreenLayer == null) {
            renderCacheState.invalidate()
            configureShaderUniforms()
            drawIntoCanvas { canvas ->
                // Force Android 13-16 HWUI to re-snapshot RuntimeShader's native SkShader on every
                // frame after uniform/input-shader updates. Compose's ShaderBrush skips Paint.setShader
                // when the Java Shader object reference is unchanged, which freezes uniforms at Frame 0.
                nativePaint.shader = null
                nativePaint.shader = shader
                canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, nativePaint)
            }
            return@Canvas
        }

        val needsRasterize = renderCacheState.needsUpdate(
            timeBits = t.toRawBits(),
            crossfadeBits = cf.toRawBits(),
            widthPx = widthPx,
            heightPx = heightPx,
            sourceSignature = staticSourceSignature,
            layerIdentity = activeOffscreenLayer,
        )
        if (needsRasterize) {
            configureShaderUniforms()
            activeOffscreenLayer.record(
                density = this,
                layoutDirection = layoutDirection,
                size = IntSize(widthPx, heightPx),
            ) {
                drawIntoCanvas { canvas ->
                    nativePaint.shader = null
                    nativePaint.shader = shader
                    canvas.nativeCanvas.drawRect(0f, 0f, widthPx.toFloat(), heightPx.toFloat(), nativePaint)
                }
            }
            renderCacheState.markUpdated(
                timeBits = t.toRawBits(),
                crossfadeBits = cf.toRawBits(),
                widthPx = widthPx,
                heightPx = heightPx,
                sourceSignature = staticSourceSignature,
                layerIdentity = activeOffscreenLayer,
            )
        }
        drawLayer(activeOffscreenLayer)
    }
}

private class AgslFluidShaderUniformCache {
    private var initialized: Boolean = false
    private var lastPrevPalette: ArtworkPalette? = null
    private var lastCurrPalette: ArtworkPalette? = null
    private var lastFallbackColorValue: ULong = 0uL
    private var lastOldShader: BitmapShader? = null
    private var lastNewShader: BitmapShader? = null
    private var lastDarkenBits: Int = 0
    private var lastWidthBits: Int = 0
    private var lastHeightBits: Int = 0
    private var lastCrossfadeBits: Int = 0

    var aspectMix: Float = 1f
        private set
    var hiBaseRed: Float = 0f
        private set
    var hiBaseGreen: Float = 0f
        private set
    var hiBaseBlue: Float = 0f
        private set
    var hiLuma: Float = 0f
        private set

    fun matchesStaticInputs(
        prevPalette: ArtworkPalette,
        currPalette: ArtworkPalette,
        fallbackColorValue: ULong,
        oldShader: BitmapShader,
        newShader: BitmapShader,
        darkenBits: Int,
        widthBits: Int,
        heightBits: Int,
        crossfadeBits: Int,
    ): Boolean = initialized &&
        lastOldShader === oldShader &&
        lastNewShader === newShader &&
        lastDarkenBits == darkenBits &&
        lastWidthBits == widthBits &&
        lastHeightBits == heightBits &&
        lastCrossfadeBits == crossfadeBits &&
        lastFallbackColorValue == fallbackColorValue &&
        lastPrevPalette == prevPalette &&
        lastCurrPalette == currPalette

    fun recordStaticInputs(
        prevPalette: ArtworkPalette,
        currPalette: ArtworkPalette,
        fallbackColorValue: ULong,
        oldShader: BitmapShader,
        newShader: BitmapShader,
        darkenBits: Int,
        widthBits: Int,
        heightBits: Int,
        crossfadeBits: Int,
        aspectMix: Float,
        hiBaseRed: Float,
        hiBaseGreen: Float,
        hiBaseBlue: Float,
        hiLuma: Float,
    ) {
        initialized = true
        lastPrevPalette = prevPalette
        lastCurrPalette = currPalette
        lastFallbackColorValue = fallbackColorValue
        lastOldShader = oldShader
        lastNewShader = newShader
        lastDarkenBits = darkenBits
        lastWidthBits = widthBits
        lastHeightBits = heightBits
        lastCrossfadeBits = crossfadeBits
        this.aspectMix = aspectMix
        this.hiBaseRed = hiBaseRed
        this.hiBaseGreen = hiBaseGreen
        this.hiBaseBlue = hiBaseBlue
        this.hiLuma = hiLuma
    }
}

internal class AgslFluidOffscreenCacheState {
    private var initialized: Boolean = false
    private var lastTimeBits: Int = 0
    private var lastCrossfadeBits: Int = 0
    private var lastWidthPx: Int = 0
    private var lastHeightPx: Int = 0
    private var lastSourceSignature: Int = 0
    private var lastRecordedLayer: Any? = null

    fun needsUpdate(
        timeBits: Int,
        crossfadeBits: Int,
        widthPx: Int,
        heightPx: Int,
        sourceSignature: Int,
        layerIdentity: Any? = null,
    ): Boolean = !initialized ||
        lastRecordedLayer !== layerIdentity ||
        lastTimeBits != timeBits ||
        lastCrossfadeBits != crossfadeBits ||
        lastWidthPx != widthPx ||
        lastHeightPx != heightPx ||
        lastSourceSignature != sourceSignature

    fun markUpdated(
        timeBits: Int,
        crossfadeBits: Int,
        widthPx: Int,
        heightPx: Int,
        sourceSignature: Int,
        layerIdentity: Any? = null,
    ) {
        initialized = true
        lastTimeBits = timeBits
        lastCrossfadeBits = crossfadeBits
        lastWidthPx = widthPx
        lastHeightPx = heightPx
        lastSourceSignature = sourceSignature
        lastRecordedLayer = layerIdentity
    }

    fun invalidate() {
        initialized = false
        lastRecordedLayer = null
    }
}

@RequiresApi(Build.VERSION_CODES.S)
@Composable
private fun RenderEffectDriftCanvas(
    oldTexture: AmStableBitmap?,
    newTexture: AmStableBitmap?,
    fallbackColor: Color,
    timeProvider: () -> Float,
    crossfadeProvider: () -> Float,
    darkenFactor: Float,
    blurRadiusPx: Float = 28f,
    modifier: Modifier = Modifier,
) {
    val oldImg = remember(oldTexture) { oldTexture?.bitmap?.asImageBitmap() }
    val newImg = remember(newTexture) { newTexture?.bitmap?.asImageBitmap() }
    val blurEffect: RenderEffect = remember(blurRadiusPx) {
        android.graphics.RenderEffect.createBlurEffect(
            blurRadiusPx,
            blurRadiusPx,
            Shader.TileMode.MIRROR,
        ).asComposeRenderEffect()
    }
    val topAlpha = (darkenFactor * 0.24f).coerceIn(0.02f, 0.20f)
    val midAlpha = (darkenFactor * 0.30f).coerceIn(0.03f, 0.26f)
    val bottomAlpha = (1f - FluidArtworkProcessor.computeVerticalVignetteFactor(0.98f, darkenFactor))
        .coerceIn(0.32f, 0.56f)
    val vignetteColors = remember(topAlpha, midAlpha, bottomAlpha) {
        intArrayOf(
            Color.Black.copy(alpha = topAlpha).toArgb(),
            Color.Black.copy(alpha = midAlpha).toArgb(),
            Color.Black.copy(alpha = lerpFloat(midAlpha, bottomAlpha, 0.55f)).toArgb(),
            Color.Black.copy(alpha = bottomAlpha).toArgb(),
        )
    }
    val vignetteStops = remember { floatArrayOf(0.0f, 0.48f, 0.78f, 1.0f) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(fallbackColor),
    ) {
        if (oldImg != null) {
            Image(
                bitmap = oldImg,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val t = timeProvider()
                        scaleX = 1.92f
                        scaleY = 1.92f
                        translationX = size.width * 0.16f * sin(t * 0.34f)
                        translationY = size.height * 0.14f * cos(t * 0.30f)
                        rotationZ = (t * 8.5f) % 360f
                        alpha = (1f - crossfadeProvider()).coerceIn(0f, 1f)
                        renderEffect = blurEffect
                    },
            )
        }
        if (newImg != null) {
            Image(
                bitmap = newImg,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val t = timeProvider()
                        scaleX = 1.92f
                        scaleY = 1.92f
                        translationX = size.width * 0.16f * sin(t * 0.34f + 0.4f)
                        translationY = size.height * 0.14f * cos(t * 0.30f + 0.9f)
                        rotationZ = (t * 8.5f) % 360f
                        alpha = crossfadeProvider().coerceIn(0f, 1f)
                        renderEffect = blurEffect
                    },
            )
            Image(
                bitmap = newImg,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val t = timeProvider()
                        val breath = 2.08f + 0.12f * sin(t * 0.46f + 0.7f)
                        scaleX = breath
                        scaleY = breath
                        translationX = size.width * 0.18f * cos(t * 0.37f + 1.8f)
                        translationY = size.height * 0.15f * sin(t * 0.33f + 0.5f)
                        rotationZ = (-t * 10.5f) % 360f
                        alpha = (0.52f + 0.12f * sin(t * 0.42f)) * crossfadeProvider().coerceIn(0f, 1f)
                        renderEffect = blurEffect
                    },
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val ditherPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                        shader = LinearGradient(
                            0f,
                            0f,
                            0f,
                            size.height.coerceAtLeast(1f),
                            vignetteColors,
                            vignetteStops,
                            Shader.TileMode.CLAMP,
                        )
                    }
                    onDrawBehind {
                        drawIntoCanvas { canvas ->
                            canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, ditherPaint)
                        }
                    }
                },
        )
    }
}

@Composable
private fun RadialGradientFluidCanvas(
    prevPalette: ArtworkPalette,
    currPalette: ArtworkPalette,
    timeProvider: () -> Float,
    crossfadeProvider: () -> Float,
    darkenFactor: Float,
    modifier: Modifier = Modifier,
) {
    val topAlpha = (darkenFactor * 0.22f).coerceIn(0.02f, 0.20f)
    val midAlpha = (darkenFactor * 0.28f).coerceIn(0.03f, 0.26f)
    val bottomAlpha = (1f - FluidArtworkProcessor.computeVerticalVignetteFactor(0.98f, darkenFactor))
        .coerceIn(0.32f, 0.56f)
    val vignetteColors = remember(topAlpha, midAlpha, bottomAlpha) {
        intArrayOf(
            Color.Black.copy(alpha = topAlpha).toArgb(),
            Color.Black.copy(alpha = midAlpha).toArgb(),
            Color.Black.copy(alpha = lerpFloat(midAlpha, bottomAlpha, 0.55f)).toArgb(),
            Color.Black.copy(alpha = bottomAlpha).toArgb(),
        )
    }
    val vignetteStops = remember { floatArrayOf(0.0f, 0.48f, 0.78f, 1.0f) }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .drawWithCache {
                val ditherPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
                    shader = LinearGradient(
                        0f,
                        0f,
                        0f,
                        size.height.coerceAtLeast(1f),
                        vignetteColors,
                        vignetteStops,
                        Shader.TileMode.CLAMP,
                    )
                }
                onDrawWithContent {
                    drawContent()
                    drawIntoCanvas { canvas ->
                        canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, ditherPaint)
                    }
                }
            },
    ) {
        val cf = crossfadeProvider().coerceIn(0f, 1f)
        val t = timeProvider()
        val fallback = if (currPalette.isDarkTheme || currPalette.isOledMode) Color(0xFF1A1A22) else Color(0xFF5D6570)

        val c0 = OklabColorMath.lerpSrgbViaOklab(
            prevPalette.fluidAnchors.getOrElse(0) { fallback },
            currPalette.fluidAnchors.getOrElse(0) { fallback },
            cf,
        )
        val c1 = OklabColorMath.lerpSrgbViaOklab(
            prevPalette.fluidAnchors.getOrElse(1) { c0 },
            currPalette.fluidAnchors.getOrElse(1) { c0 },
            cf,
        )
        val c2 = OklabColorMath.lerpSrgbViaOklab(
            prevPalette.fluidAnchors.getOrElse(2) { c0 },
            currPalette.fluidAnchors.getOrElse(2) { c0 },
            cf,
        )
        val c3 = OklabColorMath.lerpSrgbViaOklab(
            prevPalette.fluidAnchors.getOrElse(3) { c1 },
            currPalette.fluidAnchors.getOrElse(3) { c1 },
            cf,
        )

        val w0 = lerpFloat(
            prevPalette.fluidWeights.getOrElse(0) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[0] },
            currPalette.fluidWeights.getOrElse(0) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[0] },
            cf,
        )
        val w1 = lerpFloat(
            prevPalette.fluidWeights.getOrElse(1) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[1] },
            currPalette.fluidWeights.getOrElse(1) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[1] },
            cf,
        )
        val w2 = lerpFloat(
            prevPalette.fluidWeights.getOrElse(2) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[2] },
            currPalette.fluidWeights.getOrElse(2) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[2] },
            cf,
        )
        val w3 = lerpFloat(
            prevPalette.fluidWeights.getOrElse(3) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[3] },
            currPalette.fluidWeights.getOrElse(3) { ArtworkPalette.DEFAULT_FLUID_WEIGHTS[3] },
            cf,
        )

        drawRect(color = lerp(c3, Color.Black, 0.42f))

        val maxDim = max(size.width, size.height)
        val p0 = Offset(
            x = size.width * (0.68f + 0.24f * sin(t * 0.36f + 0.4f)),
            y = size.height * (0.44f + 0.24f * cos(t * 0.32f + 0.9f)),
        )
        val p1 = Offset(
            x = size.width * (0.28f + 0.25f * cos(t * 0.34f + 1.8f)),
            y = size.height * (0.58f + 0.26f * sin(t * 0.39f + 0.5f)),
        )
        val p2 = Offset(
            x = size.width * (0.56f + 0.28f * sin(t * 0.31f + 3.1f)),
            y = size.height * (0.16f + 0.20f * cos(t * 0.37f + 2.2f)),
        )
        val p3 = Offset(
            x = size.width * (0.38f + 0.26f * cos(t * 0.30f + 4.4f)),
            y = size.height * (0.82f + 0.20f * sin(t * 0.35f + 1.7f)),
        )
        val pHi = Offset(
            x = size.width * (0.62f + 0.28f * cos(t * 0.44f + 2.6f)),
            y = size.height * (0.34f + 0.24f * sin(t * 0.38f + 3.7f)),
        )

        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(c0.copy(alpha = (0.74f + w0 * 0.55f).coerceIn(0.68f, 0.96f)), Color.Transparent),
                center = p0,
                radius = maxDim * (0.44f + w0 * 0.36f),
            ),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(c1.copy(alpha = (0.66f + w1 * 0.65f).coerceIn(0.60f, 0.94f)), Color.Transparent),
                center = p1,
                radius = maxDim * (0.40f + w1 * 0.38f),
            ),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(c2.copy(alpha = (0.58f + w2 * 0.70f).coerceIn(0.52f, 0.90f)), Color.Transparent),
                center = p2,
                radius = maxDim * (0.38f + w2 * 0.36f),
            ),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(c3.copy(alpha = (0.54f + w3 * 0.68f).coerceIn(0.46f, 0.88f)), Color.Transparent),
                center = p3,
                radius = maxDim * (0.40f + (w3 + w0 * 0.15f) * 0.34f),
            ),
        )
        val hiColor = OklabColorMath.lerpSrgbViaOklab(c0, c1, 0.35f)
        val liftedHi = Color(
            red = (hiColor.red * 1.24f).coerceIn(0f, 1f),
            green = (hiColor.green * 1.24f).coerceIn(0f, 1f),
            blue = (hiColor.blue * 1.24f).coerceIn(0f, 1f),
            alpha = (0.36f + 0.10f * sin(t * 0.46f + 0.7f)).coerceIn(0.24f, 0.48f),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(liftedHi, Color.Transparent),
                center = pHi,
                radius = maxDim * 0.36f,
            ),
        )
    }
}

private const val LOG2_E: Float = 1.442695f
private const val LOBE_DECAY_HI: Float = LOG2_E / (2f * 0.20f * 0.20f)
private const val LOBE_DECAY_LO: Float = LOG2_E / (2f * 0.24f * 0.24f)
private const val PI_DOUBLE: Double = PI
private const val TWO_PI_DOUBLE: Double = 2.0 * PI
private const val PI_FLOAT: Float = PI.toFloat()

/**
 * Wraps a radian angle into `[-π, π]` using double-precision range reduction so fp16 GPU
 * trig (`sin`/`cos`) maintains angular resolution across long playback durations.
 */
internal fun wrapPhaseRadians(angle: Float): Float {
    if (!angle.isFinite()) return 0f
    var wrapped = (angle.toDouble() + PI_DOUBLE) % TWO_PI_DOUBLE
    if (wrapped < 0.0) wrapped += TWO_PI_DOUBLE
    return (wrapped - PI_DOUBLE).toFloat().coerceIn(-PI_FLOAT, PI_FLOAT)
}

private fun lerpFloat(start: Float, end: Float, fraction: Float): Float =
    start + (end - start) * fraction

// Strict Android 13-16 AGSL (SkSL) syntax:
// - All frame-constant uTime / weight / palette / tone values are hoisted to CPU uniforms
// - Uses half/half2 (fp16) for domain warp and exp2 orbital lobes (zero divisions per lobe),
//   float3 (fp32) for Oklab color conversion/mixing and tone/vignette shading, and integer-lattice
//   dual-axis 1-LSB TPDF IGN dither to prevent dark/OLED banding
// - Uses half(...) constructors only (zero illegal 'h' suffixes) and ordered smoothstep edges
internal const val AGSL_FLUID_SHADER_SRC: String = """
uniform float2 uInvResolution;
uniform float uCrossfade;
uniform float4 uCoverXform;
uniform float4 uWarp1Phases;
uniform float4 uWarp2Phases;
uniform float2 uRibbonPhase;
uniform float4 uPos01;
uniform float4 uPos23;
uniform float4 uPosHiLo;
uniform float4 uLobeWeights;
uniform float4 uLobeDecays;
uniform float4 uHiLoParams;
uniform float3 uColor0;
uniform float3 uColor1;
uniform float3 uColor2;
uniform float3 uColor3;
uniform float3 uColorHi;
uniform float3 uColorLo;
uniform float4 uToneParams;
uniform float2 uVignetteParams;
uniform shader uOldTex;
uniform shader uNewTex;

// Fast perceptual sRGB <-> Oklab helpers in fp32: gamma-2.0 linearization paired with sqrt
// re-encoding keeps both directions consistent without piecewise branches or fp16 dark banding.
float3 srgbToOklab(float3 srgb) {
    float3 rgb = clamp(srgb, float3(0.0), float3(1.0));
    float3 lin = rgb * rgb;
    float l = 0.412166 * lin.r + 0.536275 * lin.g + 0.051458 * lin.b;
    float m = 0.211859 * lin.r + 0.680719 * lin.g + 0.107407 * lin.b;
    float s = 0.088310 * lin.r + 0.281847 * lin.g + 0.630261 * lin.b;
    float3 lms = pow(max(float3(l, m, s), float3(1e-7)), float3(0.33333334));
    return float3(
        0.2104542553 * lms.x + 0.7936177850 * lms.y - 0.0040720468 * lms.z,
        1.9779984951 * lms.x - 2.4285922050 * lms.y + 0.4505937099 * lms.z,
        0.0259040371 * lms.x + 0.7827717662 * lms.y - 0.8086757660 * lms.z
    );
}

float3 oklabToSrgb(float3 lab) {
    float l_ = lab.x + 0.3963377774 * lab.y + 0.2158037573 * lab.z;
    float m_ = lab.x - 0.1055613458 * lab.y - 0.0638541728 * lab.z;
    float s_ = lab.x - 0.0894841775 * lab.y - 1.2914855480 * lab.z;
    float3 lms = float3(l_ * l_ * l_, m_ * m_ * m_, s_ * s_ * s_);
    float3 lin = float3(
        4.076725 * lms.x - 3.307217 * lms.y + 0.230759 * lms.z,
        -1.268144 * lms.x + 2.609332 * lms.y - 0.341134 * lms.z,
        -0.004112 * lms.x - 0.703476 * lms.y + 1.706863 * lms.z
    );
    return clamp(sqrt(max(lin, float3(0.0))), float3(0.0), float3(1.0));
}

float3 mixOklab(float3 a, float3 b, float t) {
    float w = clamp(t, 0.0, 1.0);
    return oklabToSrgb(mix(srgbToOklab(a), srgbToOklab(b), w));
}

half fastLobe(half2 d, half decayLog2, half weight) {
    half dist2 = dot(d, d);
    return weight * exp2(clamp(-dist2 * decayLog2, half(-14.0), half(0.0)));
}

half4 main(float2 fragCoord) {
    float2 uv = fragCoord * uInvResolution;
    half2 q = half2(uv - float2(0.5, 0.5));
    half2 rotSpace = half2(q.x * half(uRibbonPhase.y), q.y);

    // Lively, silky 2-octave organic domain warping (~13-20s cycle) in fp16
    half2 w1 = half2(
        sin(q.y * half(2.90) + half(uWarp1Phases.x)) * half(0.145) + cos(q.x * half(2.40) + half(uWarp1Phases.y)) * half(0.115),
        cos(q.x * half(2.75) + half(uWarp1Phases.z)) * half(0.145) + sin(q.y * half(2.25) + half(uWarp1Phases.w)) * half(0.115)
    );
    half2 q1 = q + w1;
    half2 w2 = half2(
        sin(q1.y * half(4.40) + half(uWarp2Phases.x)) * half(0.055) + cos(q1.x * half(3.80) + half(uWarp2Phases.y)) * half(0.040),
        cos(q1.x * half(4.10) + half(uWarp2Phases.z)) * half(0.055) + sin(q1.y * half(3.60) + half(uWarp2Phases.w)) * half(0.040)
    );
    half2 wp = q + w1 + w2;

    // Single rotated, domain-warped 48x48 RGBA_F16 cover-texture layer (2 evals only during 900ms crossfade)
    half2 coverIn = rotSpace * half2(0.76, 0.88) + w1 * half(0.76) + w2 * half(0.38);
    half2 uvA = half2(
        coverIn.x * half(uCoverXform.x) - coverIn.y * half(uCoverXform.y),
        coverIn.x * half(uCoverXform.y) + coverIn.y * half(uCoverXform.x)
    ) + half2(uCoverXform.z, uCoverXform.w) + half2(0.5, 0.5);
    float2 coordA = float2(uvA) * 48.0;

    float3 layerA = float3(uNewTex.eval(coordA).rgb);
    if (uCrossfade < 0.999) {
        layerA = mixOklab(float3(uOldTex.eval(coordA).rgb), layerA, uCrossfade);
    }

    // Flowing luminous warped accent ribbon sculpted from the single warped cover layer
    float cLuma = dot(layerA, float3(0.2126, 0.7152, 0.0722));
    half ribbonMask = smoothstep(half(-0.25), half(0.45), cos(wp.x * half(2.40) - wp.y * half(3.20) - half(uRibbonPhase.x) + half(0.90)));
    float3 ribbonGlow = clamp(layerA * (0.90 + 0.50 * cLuma), float3(0.0), float3(1.0));
    float3 coverFluid = mix(
        layerA,
        float3(1.0) - (float3(1.0) - layerA) * (float3(1.0) - ribbonGlow * 0.54),
        float(ribbonMask) * 0.56
    );

    // 4 primary orbital color pools + 2 sculptural depth lobes via fast exp2 (0 divisions per lobe)
    half k0 = fastLobe(wp - half2(uPos01.xy), half(uLobeDecays.x), half(uLobeWeights.x));
    half k1 = fastLobe(wp - half2(uPos01.zw), half(uLobeDecays.y), half(uLobeWeights.y));
    half k2 = fastLobe(wp - half2(uPos23.xy), half(uLobeDecays.z), half(uLobeWeights.z));
    half k3 = fastLobe(wp - half2(uPos23.zw), half(uLobeDecays.w), half(uLobeWeights.w));
    half kHi = fastLobe(wp - half2(uPosHiLo.xy), half(uHiLoParams.x), half(uHiLoParams.y));
    half kLo = fastLobe(wp - half2(uPosHiLo.zw), half(uHiLoParams.z), half(uHiLoParams.w));

    half kSum = max(k0 + k1 + k2 + k3 + kHi + kLo, half(0.001));
    half invKSum = half(1.0) / kSum;
    float3 lobeColor = (
        uColor0 * float(k0) +
        uColor1 * float(k1) +
        uColor2 * float(k2) +
        uColor3 * float(k3) +
        uColorHi * float(kHi) +
        uColorLo * float(kLo)
    ) * float(invKSum);

    // Blend warped cover mesh (62%) with vivid orbital palette pools (38%) in perceptual Oklab
    float3 color = mixOklab(lobeColor, coverFluid, 0.62);
    float hiShare = float(kHi * invKSum);
    float loShare = float(kLo * invKSum);
    float sculptureGain = clamp(1.0 + hiShare * 0.42 - loShare * 0.48, 0.72, 1.24);
    color = clamp(color * sculptureGain, float3(0.0), float3(1.0));

    // Vibrant chroma lift around luma eliminates muddy mid-greys while leaving true neutrals clean
    float luma = dot(color, float3(0.2126, 0.7152, 0.0722));
    color = clamp(mix(float3(luma), color, 1.18), float3(0.0), float3(1.0));

    // Theme-aware luminous balance + readability ceiling
    color *= uToneParams.x;
    float postLuma = dot(color, float3(0.2126, 0.7152, 0.0722));
    float kneeStart = uToneParams.z;
    if (postLuma > kneeStart) {
        float excess = postLuma - kneeStart;
        float softLuma = kneeStart + excess / (excess * uToneParams.w + 1.0);
        color *= softLuma / max(postLuma, 0.0001);
    }

    // Soft radial vignette + monotonic vertical bottom darkening
    half2 vq = half2(uv) - half2(0.5, 0.46);
    half radialVignette = half(1.0) - smoothstep(half(0.25), half(1.35), length(vq));
    half radialAtten = half(1.0) - (half(1.0) - radialVignette) * half(uVignetteParams.x);
    half bottomRamp = smoothstep(half(0.48), half(0.98), half(uv.y));
    half verticalAtten = half(1.0) - bottomRamp * half(uVignetteParams.y);
    color *= float(clamp(radialAtten * verticalAtten, half(0.38), half(1.0)));

    // Full-res float2-hashed integer-lattice dual-axis 1-LSB TPDF IGN dither in sRGB output space
    float ignA = fract(52.9829189 * fract(dot(fragCoord, float2(0.06711056, 0.00583715))));
    float ignB = fract(52.9829189 * fract(dot(float2(fragCoord.y, fragCoord.x) + float2(37.0, 91.0), float2(0.06711056, 0.00583715))));
    float3 triDither = float3(
        ignA + ignB - 1.0,
        fract(ignA + 0.3333333) + fract(ignB + 0.6666667) - 1.0,
        fract(ignA + 0.6666667) + fract(ignB + 0.3333333) - 1.0
    ) * (1.0 / 255.0);
    color = clamp(color + triDither, float3(0.0), float3(1.0));
    return half4(half3(color), half(1.0));
}
"""
