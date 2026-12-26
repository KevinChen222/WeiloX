package com.amplayer.navidrome.core.liquidglass.optics

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.DefaultShadowColor
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawTransform
import androidx.compose.ui.unit.Density
import kotlin.math.abs

/**
 * Callback interface implemented by standalone backdrop consumers (such as
 * [HalfResLiquidBackdropNode]) that cache post-effect offscreen layers outside a
 * [SharedBlurredBackdrop] strip and must re-bake when Layer 0 records fresh pixels or is
 * invalidated across lifecycle sleep/wake boundaries.
 */
internal interface Layer0BackdropConsumer {
    fun onLayer0Draw(layer0DrawEpoch: Long)
    fun onLayer0Invalidated()
}

/**
 * Zero-allocation indexed registry of attached [Layer0BackdropConsumer] instances on a
 * [FreezableLayerBackdrop].
 */
internal class Layer0DrawObserverRegistry {
    private val consumers = ArrayList<Layer0BackdropConsumer>(4)

    val size: Int
        get() = consumers.size

    fun register(consumer: Layer0BackdropConsumer) {
        for (i in 0 until consumers.size) {
            if (consumers[i] === consumer) return
        }
        consumers.add(consumer)
    }

    fun unregister(consumer: Layer0BackdropConsumer) {
        for (i in consumers.size - 1 downTo 0) {
            if (consumers[i] === consumer) {
                consumers.removeAt(i)
                return
            }
        }
    }

    fun notifyDraw(layer0DrawEpoch: Long) {
        if (consumers.isEmpty()) return
        for (i in 0 until consumers.size) {
            consumers[i].onLayer0Draw(layer0DrawEpoch)
        }
    }

    fun notifyInvalidated() {
        if (consumers.isEmpty()) return
        for (i in 0 until consumers.size) {
            consumers[i].onLayer0Invalidated()
        }
    }
}

internal class BackdropInverseLayerScope : GraphicsLayerScope {
    override var size: Size = Size.Unspecified
    override var density: Float = 1f
    override var fontScale: Float = 1f
    override var scaleX: Float = 1f
    override var scaleY: Float = 1f
    override var alpha: Float = 1f
    override var translationX: Float = 0f
    override var translationY: Float = 0f
    override var shadowElevation: Float = 0f
    override var ambientShadowColor: Color = DefaultShadowColor
    override var spotShadowColor: Color = DefaultShadowColor
    override var rotationX: Float = 0f
    override var rotationY: Float = 0f
    override var rotationZ: Float = 0f
    override var cameraDistance: Float = 8f
    override var transformOrigin: TransformOrigin = TransformOrigin.Center
    override var shape: Shape = RectangleShape
    override var clip: Boolean = false
    override var renderEffect: RenderEffect? = null
    override var compositingStrategy: CompositingStrategy = CompositingStrategy.Auto
    override var colorFilter: ColorFilter? = null
    override var blendMode: BlendMode = BlendMode.SrcOver

    fun reset() {
        size = Size.Unspecified
        density = 1f
        fontScale = 1f
        scaleX = 1f
        scaleY = 1f
        alpha = 1f
        translationX = 0f
        translationY = 0f
        shadowElevation = 0f
        ambientShadowColor = DefaultShadowColor
        spotShadowColor = DefaultShadowColor
        rotationX = 0f
        rotationY = 0f
        rotationZ = 0f
        cameraDistance = 8f
        transformOrigin = TransformOrigin.Center
        shape = RectangleShape
        clip = false
        renderEffect = null
        compositingStrategy = CompositingStrategy.Auto
        colorFilter = null
        blendMode = BlendMode.SrcOver
    }
}

internal fun applyInverseLayerTransform(
    drawTransform: DrawTransform,
    scope: BackdropInverseLayerScope,
    density: Density,
    layerBlock: GraphicsLayerScope.() -> Unit,
) {
    val layerSize = drawTransform.size
    scope.size = layerSize
    scope.density = density.density
    scope.fontScale = density.fontScale
    scope.layerBlock()

    val sx = scope.scaleX
    val sy = scope.scaleY
    val rz = scope.rotationZ
    if (sx == 1f && sy == 1f && rz == 0f) return

    // `DrawBackdropNode` sits inside `Modifier.graphicsLayer(layerBlock)`, so
    // `sourceCoords.localPositionOf(targetCoords, Offset.Zero)` already includes translation and
    // transformOrigin pivot shift. Invert only the linear scale/rotation at top-left, matching
    // `com.kyant.backdrop.InverseLayerScope.inverseTransformAtTopLeft`.
    if ((sx != 1f || sy != 1f) && abs(sx) > 1e-4f && abs(sy) > 1e-4f) {
        drawTransform.scale(1f / sx, 1f / sy, pivot = Offset.Zero)
    }
    if (rz != 0f) {
        drawTransform.rotate(-rz, pivot = Offset.Zero)
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun configurePyramidMaskShader(
    shader: RuntimeShader,
    widthPx: Float,
    heightPx: Float,
    padPx: Float,
    c0: Float,
    c1: Float,
    c2: Float,
    c3: Float,
    layerW: Int,
    layerH: Int,
    edgeClearPx: Float,
    edgeFadeEndPx: Float,
    level: Float,
) {
    shader.setFloatUniform("uSize", widthPx, heightPx)
    shader.setFloatUniform("uOffset", -padPx, -padPx)
    shader.setFloatUniform("uCornerRadii", c0, c1, c2, c3)
    shader.setFloatUniform("uLayerBounds", layerW - 1f, layerH - 1f)
    shader.setFloatUniform("uEdgeClearPx", edgeClearPx)
    shader.setFloatUniform("uEdgeFadeEndPx", edgeFadeEndPx)
    shader.setFloatUniform("uLevel", level)
}
