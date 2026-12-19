package com.amplayer.navidrome.core.liquidglass.optics

import android.graphics.BlurMaskFilter
import android.graphics.Color as AndroidColor
import android.graphics.Paint as AndroidPaint
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Density
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Single-pass analytical exterior drop shadow painter for translucent Liquid Glass capsules:
 * - **API 33+**: evaluates exact Gaussian `erfc()` falloff outside the rounded-rectangle SDF
 *   (strictly `0` inside the glass body so translucent capsules never darken from underneath),
 *   eliminating per-capsule offscreen `shadowLayer` FBOs, `BlurMaskFilter`, and `DstOut` masks.
 * - **API 29-32**: quantized `BlurMaskFilter` fallback with cached filter reuse.
 */
class LiquidGlassExteriorShadowPainter {
    private val agslShader: RuntimeShader? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching { RuntimeShader(LIQUID_GLASS_EXTERIOR_SHADOW_AGSL) }.getOrNull()
    } else {
        null
    }
    private val paint: AndroidPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.FILL
    }
    private val radiiBuf = FloatArray(4)
    private var cachedBlurKeyPx: Int = -1
    private var cachedBlurFilter: BlurMaskFilter? = null

    private var agslUniformsValid: Boolean = false
    private var lastCxBits: Int = 0
    private var lastCyBits: Int = 0
    private var lastHwBits: Int = 0
    private var lastHhBits: Int = 0
    private var lastC0Bits: Int = 0
    private var lastC1Bits: Int = 0
    private var lastC2Bits: Int = 0
    private var lastC3Bits: Int = 0
    private var lastOffsetYBits: Int = 0
    private var lastSigmaBits: Int = 0
    private var lastColorRBits: Int = 0
    private var lastColorGBits: Int = 0
    private var lastColorBBits: Int = 0
    private var lastAlphaBits: Int = 0

    fun draw(
        drawScope: DrawScope,
        shape: Shape,
        shadow: LiquidBackdropShadow,
    ) {
        val width = drawScope.size.width
        val height = drawScope.size.height
        if (width <= 2f || height <= 2f) return
        resolveCornerRadiiInto(shape, drawScope.size, drawScope, radiiBuf)
        drawInternal(
            drawScope = drawScope,
            left = 0f,
            top = 0f,
            width = width,
            height = height,
            c0 = radiiBuf[0],
            c1 = radiiBuf[1],
            c2 = radiiBuf[2],
            c3 = radiiBuf[3],
            shadow = shadow,
        )
    }

    /**
     * Draws the identical analytical exterior drop shadow around an arbitrary [rect] with uniform
     * [cornerRadiusPx] (used by morph containers so handoff to resting [liquidGlassSurface] has
     * exact pixel parity with zero shadow jump).
     */
    fun drawRect(
        drawScope: DrawScope,
        rect: Rect,
        cornerRadiusPx: Float,
        shadow: LiquidBackdropShadow,
    ) {
        val width = rect.width
        val height = rect.height
        if (
            !rect.left.isFinite() ||
            !rect.top.isFinite() ||
            !width.isFinite() ||
            !height.isFinite() ||
            width <= 2f ||
            height <= 2f
        ) {
            return
        }
        val maxR = min(width, height) * 0.5f
        val r = if (cornerRadiusPx.isFinite()) cornerRadiusPx.coerceIn(0f, maxR) else 0f
        drawInternal(
            drawScope = drawScope,
            left = rect.left,
            top = rect.top,
            width = width,
            height = height,
            c0 = r,
            c1 = r,
            c2 = r,
            c3 = r,
            shadow = shadow,
        )
    }

    private fun drawInternal(
        drawScope: DrawScope,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        c0: Float,
        c1: Float,
        c2: Float,
        c3: Float,
        shadow: LiquidBackdropShadow,
    ) {
        val effectiveAlpha = (shadow.color.alpha * shadow.alpha).let {
            if (it.isFinite()) it.coerceIn(0f, 1f) else 0f
        }
        val radiusPx = with(drawScope) { shadow.radius.toPx() }
        if (
            effectiveAlpha <= 0.002f ||
            !radiusPx.isFinite() ||
            radiusPx <= 0.5f ||
            width <= 2f ||
            height <= 2f
        ) {
            return
        }

        val offsetYPx = with(drawScope) { shadow.offsetY.toPx() }.let {
            if (it.isFinite()) it else 0f
        }
        val shader = agslShader
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
            // Matches Skia BlurMaskFilter(radius, NORMAL): sigma = radius * 0.57735 + 0.5
            val sigma = (radiusPx * 0.57735f + 0.5f).coerceAtLeast(1f)
            val pad = (sigma * 3.0f).coerceAtLeast(radiusPx * 1.75f)
            val extraTop = max(0f, -offsetYPx)
            val extraBottom = max(0f, offsetYPx)
            val cx = left + width * 0.5f
            val cy = top + height * 0.5f
            val hw = width * 0.5f
            val hh = height * 0.5f
            val cr = shadow.color.red
            val cg = shadow.color.green
            val cb = shadow.color.blue
            if (
                !agslUniformsValid ||
                paint.shader !== shader ||
                cx.toRawBits() != lastCxBits ||
                cy.toRawBits() != lastCyBits ||
                hw.toRawBits() != lastHwBits ||
                hh.toRawBits() != lastHhBits ||
                c0.toRawBits() != lastC0Bits ||
                c1.toRawBits() != lastC1Bits ||
                c2.toRawBits() != lastC2Bits ||
                c3.toRawBits() != lastC3Bits ||
                offsetYPx.toRawBits() != lastOffsetYBits ||
                sigma.toRawBits() != lastSigmaBits ||
                cr.toRawBits() != lastColorRBits ||
                cg.toRawBits() != lastColorGBits ||
                cb.toRawBits() != lastColorBBits ||
                effectiveAlpha.toRawBits() != lastAlphaBits
            ) {
                agslUniformsValid = true
                lastCxBits = cx.toRawBits()
                lastCyBits = cy.toRawBits()
                lastHwBits = hw.toRawBits()
                lastHhBits = hh.toRawBits()
                lastC0Bits = c0.toRawBits()
                lastC1Bits = c1.toRawBits()
                lastC2Bits = c2.toRawBits()
                lastC3Bits = c3.toRawBits()
                lastOffsetYBits = offsetYPx.toRawBits()
                lastSigmaBits = sigma.toRawBits()
                lastColorRBits = cr.toRawBits()
                lastColorGBits = cg.toRawBits()
                lastColorBBits = cb.toRawBits()
                lastAlphaBits = effectiveAlpha.toRawBits()
                shader.setFloatUniform("uRectCenter", cx, cy)
                shader.setFloatUniform("uHalfSize", hw, hh)
                shader.setFloatUniform("uCornerRadii", c0, c1, c2, c3)
                shader.setFloatUniform("uOffset", 0f, offsetYPx)
                shader.setFloatUniform("uSigma", sigma)
                shader.setFloatUniform(
                    "uShadowColor",
                    cr,
                    cg,
                    cb,
                    effectiveAlpha,
                )
                // Re-bind shader so Android 13-16 HWUI snapshots updated RuntimeShader uniforms.
                paint.shader = null
                paint.shader = shader
            }
            paint.maskFilter = null
            paint.alpha = 255
            drawScope.drawIntoCanvas { canvas ->
                canvas.nativeCanvas.drawRect(
                    left - pad,
                    top - pad - extraTop,
                    left + width + pad,
                    top + height + pad + extraBottom,
                    paint,
                )
            }
            return
        }

        val quantizedBlur = radiusPx.roundToInt().coerceIn(1, 160)
        if (quantizedBlur != cachedBlurKeyPx || cachedBlurFilter == null) {
            cachedBlurKeyPx = quantizedBlur
            cachedBlurFilter = BlurMaskFilter(quantizedBlur.toFloat(), BlurMaskFilter.Blur.NORMAL)
        }
        paint.shader = null
        paint.maskFilter = cachedBlurFilter
        paint.color = AndroidColor.argb(
            (effectiveAlpha * 255f).roundToInt().coerceIn(0, 255),
            (shadow.color.red * 255f).roundToInt().coerceIn(0, 255),
            (shadow.color.green * 255f).roundToInt().coerceIn(0, 255),
            (shadow.color.blue * 255f).roundToInt().coerceIn(0, 255),
        )
        drawScope.drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawRoundRect(
                left,
                top + offsetYPx,
                left + width,
                top + height + offsetYPx,
                c0,
                c0,
                paint,
            )
        }
    }
}

internal fun resolveCornerRadiiInto(
    shape: Shape,
    size: Size,
    density: Density,
    out: FloatArray,
) {
    val maxR = min(size.width, size.height) * 0.5f
    if (shape == CircleShape) {
        out[0] = maxR
        out[1] = maxR
        out[2] = maxR
        out[3] = maxR
        return
    }
    if (shape is CornerBasedShape) {
        out[0] = shape.topStart.toPx(size, density).coerceIn(0f, maxR)
        out[1] = shape.topEnd.toPx(size, density).coerceIn(0f, maxR)
        out[2] = shape.bottomEnd.toPx(size, density).coerceIn(0f, maxR)
        out[3] = shape.bottomStart.toPx(size, density).coerceIn(0f, maxR)
        return
    }
    out[0] = 0f
    out[1] = 0f
    out[2] = 0f
    out[3] = 0f
}
