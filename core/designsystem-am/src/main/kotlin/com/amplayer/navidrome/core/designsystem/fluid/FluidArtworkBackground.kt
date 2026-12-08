package com.amplayer.navidrome.core.designsystem.fluid

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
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
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    val isLifecycleStarted = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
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

        val motionScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        val sysScale = readSystemAnimatorScale(context)
        if (!hadPrevious || motionScale <= 0f || sysScale <= 0f) {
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
    }

    // Smooth 60fps fluid clock with zero-idle gating (pauses automatically behind modals/menus).
    // Intentionally excludes darkenBoost from keys so Controls <-> Lyrics spring transitions
    // never cancel/restart the clock mid-motion.
    LaunchedEffect(isExpanded, isPlaying, isLifecycleStarted, isPausedByModal) {
        val motionScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        val sysScale = readSystemAnimatorScale(context)
        val powerSave = isPowerSaveEnabled(context)
        if (!FluidArtworkProcessor.shouldRunFluidClock(
                isExpanded = isExpanded,
                isPlaying = isPlaying,
                isLifecycleStarted = isLifecycleStarted,
                motionDurationScale = motionScale,
                systemAnimatorScale = sysScale,
                isPowerSaveMode = powerSave,
                isPausedByModal = isPausedByModal,
            )
        ) {
            return@LaunchedEffect
        }

        val frameIntervalNanos = FluidArtworkProcessor.computeFrameIntervalNanos()
        var lastStepNanos = 0L
        while (true) {
            val liveScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
            if (liveScale <= 0f) return@LaunchedEffect
            withInfiniteAnimationFrameNanos { frameNanos ->
                if (lastStepNanos == 0L) {
                    lastStepNanos = frameNanos
                    return@withInfiniteAnimationFrameNanos
                }
                val deltaNanos = frameNanos - lastStepNanos
                if (FluidArtworkProcessor.shouldStepFluidFrame(deltaNanos, frameIntervalNanos)) {
                    lastStepNanos = frameNanos
                    val deltaSec = (deltaNanos / 1_000_000_000f).coerceAtMost(0.1f)
                    timeSeconds.floatValue = (timeSeconds.floatValue + deltaSec) % 3600f
                }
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
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    }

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

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(fallbackColor),
    ) {
        val sNew = newShader ?: return@Canvas
        val sOld = oldShader ?: sNew
        if (size.width <= 0f || size.height <= 0f) return@Canvas

        val cf = crossfadeProvider().coerceIn(0f, 1f)
        val c0 = lerp(prevC0, currC0, cf)
        val c1 = lerp(prevC1, currC1, cf)
        val c2 = lerp(prevC2, currC2, cf)
        val c3 = lerp(prevC3, currC3, cf)

        shader.setFloatUniform("uResolution", size.width, size.height)
        shader.setFloatUniform("uTime", timeProvider())
        shader.setFloatUniform("uCrossfade", cf)
        shader.setFloatUniform("uDarkenFactor", darkenFactor)
        shader.setFloatUniform("uColor0", c0.red, c0.green, c0.blue)
        shader.setFloatUniform("uColor1", c1.red, c1.green, c1.blue)
        shader.setFloatUniform("uColor2", c2.red, c2.green, c2.blue)
        shader.setFloatUniform("uColor3", c3.red, c3.green, c3.blue)
        shader.setFloatUniform(
            "uWeights",
            lerpFloat(prevW0, currW0, cf),
            lerpFloat(prevW1, currW1, cf),
            lerpFloat(prevW2, currW2, cf),
            lerpFloat(prevW3, currW3, cf),
        )
        shader.setInputShader("uOldTex", sOld)
        shader.setInputShader("uNewTex", sNew)

        drawIntoCanvas { canvas ->
            // Force Android 13-16 HWUI to re-snapshot RuntimeShader's native SkShader on every
            // frame after uniform/input-shader updates. Compose's ShaderBrush skips Paint.setShader
            // when the Java Shader object reference is unchanged, which freezes uniforms at Frame 0.
            nativePaint.shader = null
            nativePaint.shader = shader
            canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, nativePaint)
        }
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
    val verticalVignetteBrush = remember(darkenFactor) {
        val topAlpha = (darkenFactor * 0.24f).coerceIn(0.02f, 0.20f)
        val midAlpha = (darkenFactor * 0.30f).coerceIn(0.03f, 0.26f)
        val bottomAlpha = (1f - FluidArtworkProcessor.computeVerticalVignetteFactor(0.98f, darkenFactor))
            .coerceIn(0.32f, 0.56f)
        Brush.verticalGradient(
            0.0f to Color.Black.copy(alpha = topAlpha),
            0.48f to Color.Black.copy(alpha = midAlpha),
            0.78f to Color.Black.copy(alpha = lerpFloat(midAlpha, bottomAlpha, 0.55f)),
            1.0f to Color.Black.copy(alpha = bottomAlpha),
        )
    }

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
                .background(verticalVignetteBrush),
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
    Canvas(modifier = modifier.fillMaxSize()) {
        val cf = crossfadeProvider().coerceIn(0f, 1f)
        val t = timeProvider()
        val fallback = if (currPalette.isDarkTheme || currPalette.isOledMode) Color(0xFF1A1A22) else Color(0xFF5D6570)

        val c0 = lerp(
            prevPalette.fluidAnchors.getOrElse(0) { fallback },
            currPalette.fluidAnchors.getOrElse(0) { fallback },
            cf,
        )
        val c1 = lerp(
            prevPalette.fluidAnchors.getOrElse(1) { c0 },
            currPalette.fluidAnchors.getOrElse(1) { c0 },
            cf,
        )
        val c2 = lerp(
            prevPalette.fluidAnchors.getOrElse(2) { c0 },
            currPalette.fluidAnchors.getOrElse(2) { c0 },
            cf,
        )
        val c3 = lerp(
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
        val hiColor = lerp(c0, c1, 0.35f)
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

        val topAlpha = (darkenFactor * 0.22f).coerceIn(0.02f, 0.20f)
        val midAlpha = (darkenFactor * 0.28f).coerceIn(0.03f, 0.26f)
        val bottomAlpha = (1f - FluidArtworkProcessor.computeVerticalVignetteFactor(0.98f, darkenFactor))
            .coerceIn(0.32f, 0.56f)
        drawRect(
            brush = Brush.verticalGradient(
                0.0f to Color.Black.copy(alpha = topAlpha),
                0.48f to Color.Black.copy(alpha = midAlpha),
                0.78f to Color.Black.copy(alpha = lerpFloat(midAlpha, bottomAlpha, 0.55f)),
                1.0f to Color.Black.copy(alpha = bottomAlpha),
            ),
        )
    }
}

private fun lerpFloat(start: Float, end: Float, fraction: Float): Float =
    start + (end - start) * fraction

private fun readSystemAnimatorScale(context: Context): Float = runCatching {
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    )
}.getOrDefault(1f)

private fun isPowerSaveEnabled(context: Context): Boolean = runCatching {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    pm?.isPowerSaveMode == true
}.getOrDefault(false)

// Strict Android 13-16 AGSL (SkSL) syntax:
// - Uniform shaders are sampled directly inside main() (SkSL forbids `shader` function parameters)
// - Steady state (uCrossfade >= 0.999) skips uOldTex evaluation, halving fragment texture reads
// - Uses half(...) constructors only (zero illegal 'h' suffixes) and ordered smoothstep edges
internal const val AGSL_FLUID_SHADER_SRC: String = """
uniform float2 uResolution;
uniform float uTime;
uniform float uCrossfade;
uniform float uDarkenFactor;
uniform float3 uColor0;
uniform float3 uColor1;
uniform float3 uColor2;
uniform float3 uColor3;
uniform float4 uWeights;
uniform shader uOldTex;
uniform shader uNewTex;

float2 rotate2d(float2 uv, float angle) {
    float s = sin(angle);
    float c = cos(angle);
    return float2(uv.x * c - uv.y * s, uv.x * s + uv.y * c);
}

float lobeKernel(float2 d, float sigma, float weight) {
    float dist2 = dot(d, d);
    float invTwoSigma2 = 1.0 / max(2.0 * sigma * sigma, 0.015);
    float gauss = exp(-dist2 * invTwoSigma2);
    float tail = 0.025 / (dist2 + sigma * sigma + 0.10);
    return weight * (gauss + tail);
}

half4 main(float2 fragCoord) {
    float2 res = max(uResolution, float2(1.0, 1.0));
    float2 uv = fragCoord / res;
    float aspect = clamp(res.x / res.y, 0.42, 2.40);

    // Normalized centered viewport coordinates preserve full horizontal & vertical lobe separation
    // on narrow portrait phones (avoiding aspect-squash lobe collapse into flat midtone soup).
    float2 q = uv - float2(0.5, 0.5);
    float2 rotSpace = float2(q.x * mix(1.0, aspect, 0.28), q.y);

    // Lively, silky 2-octave organic domain warping (~13-20s cycle, clearly visible within 1-2s)
    float t = uTime;
    float2 w1 = float2(
        sin(q.y * 2.90 + t * 0.42) * 0.145 + cos(q.x * 2.40 - t * 0.34) * 0.115,
        cos(q.x * 2.75 + t * 0.38) * 0.145 + sin(q.y * 2.25 + t * 0.31) * 0.115
    );
    float2 q1 = q + w1;
    float2 w2 = float2(
        sin(q1.y * 4.40 - t * 0.48 + 1.25) * 0.055 + cos(q1.x * 3.80 + t * 0.36) * 0.040,
        cos(q1.x * 4.10 + t * 0.44 + 2.35) * 0.055 + sin(q1.y * 3.60 - t * 0.33) * 0.040
    );
    float2 wp = q + w1 + w2;

    // 3 counter-rotating, domain-warped, stretched cover-texture layers (TileMode.MIRROR seamless)
    float2 driftA = float2(0.24 * sin(t * 0.33 + 0.3), 0.22 * cos(t * 0.29 + 1.1));
    float2 uvA = rotate2d(rotSpace * float2(0.76, 0.88) + w1 * 0.72 + w2 * 0.35, t * 0.24) + driftA + float2(0.5, 0.5);

    float2 driftB = float2(0.26 * cos(t * 0.37 + 2.1), 0.24 * sin(t * 0.32 + 0.6));
    float2 uvB = rotate2d(rotSpace * float2(0.92, 0.68) - w1 * 0.62 + w2 * 0.48, -t * 0.29 + 1.57) + driftB + float2(0.5, 0.5);

    float breathScale = 0.64 + 0.07 * sin(t * 0.46 + 0.8);
    float2 driftC = float2(0.30 * sin(t * 0.41 + 3.4), 0.26 * cos(t * 0.35 + 2.5));
    float2 uvC = rotate2d(rotSpace * breathScale + w1 * 0.95 - w2 * 0.42, t * 0.19 - 2.10) + driftC + float2(0.5, 0.5);

    float2 coordA = uvA * 48.0;
    float2 coordB = uvB * 48.0;
    float2 coordC = uvC * 48.0;

    float3 layerA = float3(uNewTex.eval(coordA).rgb);
    float3 layerB = float3(uNewTex.eval(coordB).rgb);
    float3 layerC = float3(uNewTex.eval(coordC).rgb);
    if (uCrossfade < 0.999) {
        layerA = mix(float3(uOldTex.eval(coordA).rgb), layerA, uCrossfade);
        layerB = mix(float3(uOldTex.eval(coordB).rgb), layerB, uCrossfade);
        layerC = mix(float3(uOldTex.eval(coordC).rgb), layerC, uCrossfade);
    }

    // Spatial flow mask interleaves counter-rotating currents without averaging hues into grey
    float flowMaskAB = smoothstep(-0.38, 0.38, sin(wp.x * 3.10 + wp.y * 2.20 + t * 0.38));
    float3 coverBase = mix(layerA, layerB, mix(0.22, 0.78, flowMaskAB));

    // Flowing luminous warped accent ribbon from layerC
    float cLuma = dot(layerC, float3(0.2126, 0.7152, 0.0722));
    float ribbonMask = smoothstep(-0.25, 0.45, cos(wp.x * 2.40 - wp.y * 3.20 - t * 0.44 + 0.90));
    float3 ribbonGlow = clamp(layerC * (0.90 + 0.50 * cLuma), float3(0.0), float3(1.0));
    float3 coverFluid = mix(
        coverBase,
        float3(1.0) - (float3(1.0) - coverBase) * (float3(1.0) - ribbonGlow * 0.58),
        ribbonMask * 0.62
    );

    // Normalize cover-area weights with balanced floor so all 4 palette pools stay vivid
    float4 w = max(uWeights, float4(0.08));
    float wSum = max(w.x + w.y + w.z + w.w, 0.001);
    w /= wSum;

    // 4 primary orbital color pools + 2 sculptural depth lobes (~22-30% viewport travel)
    float2 cPos0 = float2(
        0.24 + 0.25 * sin(t * 0.36 + 0.4),
       -0.06 + 0.26 * cos(t * 0.32 + 0.9)
    );
    float2 cPos1 = float2(
       -0.26 + 0.26 * cos(t * 0.34 + 1.8),
        0.10 + 0.28 * sin(t * 0.39 + 0.5)
    );
    float2 cPos2 = float2(
        0.08 + 0.30 * sin(t * 0.31 + 3.1),
       -0.38 + 0.22 * cos(t * 0.37 + 2.2)
    );
    float2 cPos3 = float2(
       -0.14 + 0.28 * cos(t * 0.30 + 4.4),
        0.36 + 0.22 * sin(t * 0.35 + 1.7)
    );
    float2 cPosHi = float2(
        0.16 + 0.30 * cos(t * 0.44 + 2.6),
       -0.18 + 0.26 * sin(t * 0.38 + 3.7)
    );
    float2 cPosLo = float2(
        0.18 + 0.26 * sin(t * 0.29 + 5.1),
        0.40 + 0.20 * cos(t * 0.33 + 0.8)
    );

    float breath = 1.0 + 0.08 * sin(t * 0.46 + 0.7);
    float3 hiBase = mix(uColor0, uColor1, 0.32);
    float hiLuma = dot(hiBase, float3(0.2126, 0.7152, 0.0722));
    float3 colorHi = clamp(mix(float3(hiLuma), hiBase, 1.28) * (1.38 * breath), float3(0.0), float3(1.0));
    float3 colorLo = mix(uColor3, uColor0, 0.22) * 0.48;

    float k0 = lobeKernel(wp - cPos0, 0.19 + w.x * 0.12, 0.65 + w.x * 1.10);
    float k1 = lobeKernel(wp - cPos1, 0.18 + w.y * 0.11, 0.58 + w.y * 1.05);
    float k2 = lobeKernel(wp - cPos2, 0.18 + w.z * 0.11, 0.52 + w.z * 1.00);
    float k3 = lobeKernel(wp - cPos3, 0.20 + w.w * 0.11, 0.50 + w.w * 0.90);
    float kHi = lobeKernel(wp - cPosHi, 0.20, 0.48);
    float kLo = lobeKernel(wp - cPosLo, 0.24, 0.46);

    float kSum = max(k0 + k1 + k2 + k3 + kHi + kLo, 0.0001);
    float3 lobeColor = (
        uColor0 * k0 +
        uColor1 * k1 +
        uColor2 * k2 +
        uColor3 * k3 +
        colorHi * kHi +
        colorLo * kLo
    ) / kSum;

    // Blend warped multi-layer cover mesh (62%) with vivid orbital palette pools (38%),
    // sculpted by the moving highlight/trough field for real luminous peaks vs deep shadow pools.
    float3 color = mix(lobeColor, coverFluid, 0.62);
    float hiShare = kHi / kSum;
    float loShare = kLo / kSum;
    float sculptureGain = clamp(1.0 + hiShare * 0.42 - loShare * 0.48, 0.72, 1.24);
    color = clamp(color * sculptureGain, float3(0.0), float3(1.0));

    // Vibrant chroma lift around luma eliminates muddy mid-greys while leaving true neutrals clean
    float luma = dot(color, float3(0.2126, 0.7152, 0.0722));
    color = clamp(mix(float3(luma), color, 1.26), float3(0.0), float3(1.0));

    // Theme-aware luminous balance + readability ceiling: preserves ~46-54% highlight pockets on
    // Now Playing and crisp ~8:1+ white lyrics contrast under darkenBoost without crushing troughs.
    float baseGain = clamp(1.36 - uDarkenFactor * 0.74, 0.66, 1.32);
    color *= baseGain;
    float postLuma = dot(color, float3(0.2126, 0.7152, 0.0722));
    float lumaCeiling = clamp(0.53 - uDarkenFactor * 0.34, 0.36, 0.53);
    float kneeStart = lumaCeiling * 0.78;
    if (postLuma > kneeStart) {
        float span = max(lumaCeiling - kneeStart, 0.01);
        float excess = postLuma - kneeStart;
        float softLuma = kneeStart + span * (excess / (excess + span));
        color *= softLuma / max(postLuma, 0.0001);
    }

    // Soft radial vignette (edge0 < edge1) + monotonic vertical bottom darkening (~40-45% at bottom)
    float radialVignette = 1.0 - smoothstep(0.25, 1.35, length(uv - float2(0.5, 0.46)));
    float radialAtten = 1.0 - (1.0 - radialVignette) * clamp(0.10 + uDarkenFactor * 0.16, 0.10, 0.18);
    float bottomRamp = smoothstep(0.48, 0.98, uv.y);
    float bottomStrength = clamp(0.32 + uDarkenFactor * 0.62, 0.32, 0.46);
    float verticalAtten = 1.0 - bottomRamp * bottomStrength;
    color *= clamp(radialAtten * verticalAtten, 0.38, 1.0);

    // Triangular-PDF sub-LSB interleaved gradient noise dither eliminating OLED dark banding
    float n1 = fract(52.9829189 * fract(dot(fragCoord, float2(0.06711056, 0.00583715))));
    float n2 = fract(52.9829189 * fract(dot(fragCoord + float2(17.0, 31.0), float2(0.06711056, 0.00583715))));
    float triDither = (n1 - n2) * (0.75 / 255.0);
    color = clamp(color + float3(triDither), float3(0.0), float3(1.0));
    return half4(half3(color), half(1.0));
}
"""
