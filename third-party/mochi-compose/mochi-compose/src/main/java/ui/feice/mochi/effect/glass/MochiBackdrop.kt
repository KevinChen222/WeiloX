// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

@file:Suppress("ktlint:compose:compositionlocal-allowlist") // The backdrop source is window plumbing, like LocalMochiMaterials.

package ui.feice.mochi.effect.glass

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.TraversableNode
import androidx.compose.ui.node.TraversableNode.Companion.TraverseDescendantsAction
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.node.traverseDescendants
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.kyant.backdrop.Backdrop
import kotlin.math.ceil
import kotlin.math.min
import ui.feice.mochi.effect.glass.engine.GlassBody
import ui.feice.mochi.theme.MochiDefaults

/**
 * 玻璃背后的内容来源。页面内容加 [mochiBackdropSource]，浮在上面的栏（玻璃）通过 [LocalMochiBackdrop] 拿到它：
 *
 * ```kotlin
 * val backdrop = rememberMochiBackdrop()
 * Box {
 *     PageContent(Modifier.mochiBackdropSource(backdrop))
 *     CompositionLocalProvider(LocalMochiBackdrop provides backdrop) {
 *         MochiTabBar(…)
 *     }
 * }
 * ```
 *
 * 玻璃不能画在来源里面（会画到自己身上）：栏和内容是兄弟，栏在后面。
 * 来源有独立的绘制边界：内容变化时才更新录制，兄弟控件的动画不会连带重录整页。
 * 玻璃引用这个图层，所以内容滚动时玻璃跟着变。
 */
@Stable
public class MochiBackdrop internal constructor(
    internal val layer: Backdrop,
    internal val epochProvider: (() -> Long)? = null,
) {
    /** 面色读的那份：和本体同一份 */
    internal val face: Backdrop get() = layer

    /** 稳定复用的背景源包装，避免每次重组新建实例击穿下游 remember(material, source) */
    internal val source: GlassSource = GlassSource(layer, layer, epochProvider = epochProvider)
}

/**
 * Wraps an externally recorded `com.kyant.backdrop.Backdrop` handle (for example from a host app's
 * own backdrop capture layer) into a [MochiBackdrop] without allocating any duplicate `GraphicsLayer`
 * capture node. Returns `null` when [raw] is `null` or not a compatible `Backdrop` instance.
 *
 * Optional [epochProvider] reports `0L` while the external backdrop has not yet recorded its first
 * frame and a positive monotonic epoch (`>= 1L`) as recorded content updates.
 */
public fun mochiBackdropFromRaw(
    raw: Any?,
    epochProvider: (() -> Long)? = null,
): MochiBackdrop? {
    if (raw == null) return null
    if (raw is MochiBackdrop) {
        return if (epochProvider == null || raw.epochProvider === epochProvider) {
            raw
        } else {
            MochiBackdrop(raw.layer, epochProvider)
        }
    }
    return if (raw is Backdrop) MochiBackdrop(raw, epochProvider) else null
}

/**
 * Provides an externally recorded [backdrop] to both [LocalMochiBackdrop] and Mochi's overlay
 * backdrop pipeline (`LocalGlassSources`), enabling live glass menus, popovers, and alerts with
 * zero duplicate recording passes. Passing `null` clears the bridged overlay sources so glass
 * surfaces fall back cleanly to static frosted rendering.
 */
@Composable
public fun ProvideMochiExternalBackdrop(
    backdrop: MochiBackdrop?,
    content: @Composable () -> Unit,
) {
    val currentSources = LocalGlassSources.current
    val bridgedSources = remember(currentSources, backdrop) {
        currentSources.copy(
            window = backdrop?.source,
            page = backdrop,
        )
    }
    CompositionLocalProvider(
        LocalMochiBackdrop provides backdrop,
        LocalGlassSources provides bridgedSources,
        content = content,
    )
}

/**
 * 抑制液态玻璃绘制的嵌套深度计数（仅主线程读写）：当外部窗口级捕获或特殊转场需要跳过玻璃渲染时递增，
 * 液态玻璃节点在 `draw()` 入口检查 `depth > 0` 立即返回。
 */
internal object GlassDrawSuppression {
    var depth: Int = 0
}

/** 同节点滚动边缘模糊宿主遍历键，供 [mochiBackdropSource] 自动发现并复用其单次录制 */
internal const val ScrollEdgeBlurHostKey: String = "ui.feice.mochi.ScrollEdgeBlurHost"

/**
 * 同节点滚动边缘模糊宿主契约：绑定 [MochiLayerBackdrop] 后由宿主直接发布单次录制与顶带烘焙层，
 * 使外层 [mochiBackdropSource] 零额外离屏录制。
 */
internal interface ScrollEdgeBlurHost : TraversableNode {
    fun bindBackdrop(target: MochiLayerBackdrop)

    fun unbindBackdrop(target: MochiLayerBackdrop)
}

/**
 * 可共享 ROI 模糊金字塔的背景来源接口：同一来源下的多个液态玻璃节点共享一份两节点 Offscreen 烘焙金字塔，
 * 并支持将均匀半透明底色（如顶栏渐隐）通过线性模糊恒等式直接下推到着色器 [underTint]，免除叠加离屏层。
 */
internal interface SharedPyramidProvider {
    fun activeSharedBackdrop(coordinates: LayoutCoordinates? = null): MochiLayerBackdrop?

    fun underTint(): Color = Color.Unspecified
}

/** 平时不绘制任何内容的可选叠加背景来源：空闲时允许 [MochiCombinedBackdrop] 透传底层共享金字塔 */
internal interface IdleSkipBackdrop {
    fun isBackdropIdle(coordinates: LayoutCoordinates? = null): Boolean
}

/**
 * 线性预染色背景包装：在底层 [base] 之上叠加均匀底色 [tint]，由于线性模糊满足
 * `Blur(mix(B, T.rgb, T.a)) == mix(Blur(B), T.rgb, T.a)`，液态玻璃节点可直接复用 [base] 的共享金字塔，
 * 在着色器内完成一次 `mix`，省掉独立的渐隐录制层（fadeLayer）。
 */
@Stable
internal class UnderTintBackdrop(val base: Backdrop, val tint: () -> Color) :
    Backdrop,
    SharedPyramidProvider,
    MotionKeyedBackdrop {
    override val isCoordinatesDependent: Boolean get() = base.isCoordinatesDependent

    override fun DrawScope.drawBackdrop(density: Density, coordinates: LayoutCoordinates?, layerBlock: (GraphicsLayerScope.() -> Unit)?) {
        with(base) { drawBackdrop(density, coordinates, layerBlock) }
        val t = tint()
        if (t != Color.Unspecified && t.alpha > 0f) {
            drawRect(t, topLeft = Offset(-1e5f, -1e5f), size = Size(2e5f, 2e5f))
        }
    }

    override fun activeSharedBackdrop(coordinates: LayoutCoordinates?): MochiLayerBackdrop? = base.resolveSharedBackdrop(coordinates)

    override fun underTint(): Color = compositeUnderTint(base.resolveUnderTint(), tint())

    override fun motionKey(coordinates: LayoutCoordinates, out: MutableList<Any>): Boolean {
        out += tint()
        return base.motionKey(coordinates, out)
    }
}

/** 创建基于均匀叠加底色的 [UnderTintBackdrop]，底色在绘制阶段读取不触发重组 */
@Composable
internal fun rememberUnderTintBackdrop(base: Backdrop, tint: () -> Color): Backdrop {
    val current = rememberUpdatedState(tint)
    return remember(base) { UnderTintBackdrop(base) { current.value() } }
}

internal fun Backdrop.resolveSharedBackdrop(coordinates: LayoutCoordinates? = null): MochiLayerBackdrop? = when (this) {
    is SharedPyramidProvider -> activeSharedBackdrop(coordinates)
    is MochiCombinedBackdrop -> resolveCombinedSharedBackdrop(parts, coordinates)
    else -> null
}

private fun resolveCombinedSharedBackdrop(parts: List<Backdrop>, coordinates: LayoutCoordinates?): MochiLayerBackdrop? {
    if (parts.isEmpty()) return null
    var shared: MochiLayerBackdrop? = null
    for (i in parts.indices) {
        val p = parts[i]
        if (p is IdleSkipBackdrop && p.isBackdropIdle(coordinates)) continue
        if (shared == null) {
            shared = p.resolveSharedBackdrop(coordinates) ?: return null
        } else {
            return null
        }
    }
    return shared
}

internal fun Backdrop.resolveUnderTint(coordinates: LayoutCoordinates? = null): Color = when (this) {
    is SharedPyramidProvider -> underTint()

    is MochiCombinedBackdrop -> {
        var acc = Color.Unspecified
        for (i in parts.indices) {
            val p = parts[i]
            if (p is IdleSkipBackdrop && p.isBackdropIdle(coordinates)) continue
            acc = compositeUnderTint(acc, p.resolveUnderTint(coordinates))
        }
        acc
    }

    else -> Color.Unspecified
}

/** 采集底层 [MochiLayerBackdrop] 的内容代次；非受管来源返回 -1，用于非冻结玻璃的静态缓存失效校验 */
internal fun Backdrop.resolveSourceGeneration(coordinates: LayoutCoordinates? = null): Int = when (this) {
    is MochiLayerBackdrop -> sourceGeneration

    is UnderTintBackdrop -> base.resolveSourceGeneration(coordinates)

    is MochiCombinedBackdrop -> {
        var hash = 0
        var anyManaged = false
        for (i in parts.indices) {
            val p = parts[i]
            if (p is IdleSkipBackdrop && p.isBackdropIdle(coordinates)) continue
            val g = p.resolveSourceGeneration(coordinates)
            if (g >= 0) {
                anyManaged = true
                hash = 31 * hash + g
            }
        }
        if (anyManaged) hash and 0x7FFFFFFF else -1
    }

    else -> -1
}

/** 采集底层 [MochiLayerBackdrop] 当前背景色；用于暗黑模式或主题底色切换时及时失效冻结/静态快照 */
internal fun Backdrop.resolveBackdropBgColor(coordinates: LayoutCoordinates? = null): Color = when (this) {
    is MochiLayerBackdrop -> currentBackgroundColor()

    is UnderTintBackdrop -> base.resolveBackdropBgColor(coordinates)

    is MochiCombinedBackdrop -> {
        var bg = Color.Unspecified
        for (i in parts.indices) {
            val p = parts[i]
            if (p is IdleSkipBackdrop && p.isBackdropIdle(coordinates)) continue
            val c = p.resolveBackdropBgColor(coordinates)
            if (c != Color.Unspecified) {
                bg = c
                break
            }
        }
        bg
    }

    else -> Color.Unspecified
}

/** 剥离外层 [UnderTintBackdrop] 包装，让本地离屏录制仅采集干净的底层内容，均匀底色改由着色器线性叠加 */
internal fun unwrapUnderTint(backdrop: Backdrop): Backdrop {
    var cur = backdrop
    while (cur is UnderTintBackdrop) {
        cur = cur.base
    }
    return cur
}

/** 仅合成外层 [UnderTintBackdrop] 链上的均匀底色（与 [unwrapUnderTint] 严格配对，避免内部组合来源重复叠加） */
internal fun Backdrop.resolveOuterUnderTint(): Color {
    if (this !is UnderTintBackdrop) return Color.Unspecified
    return compositeUnderTint(base.resolveOuterUnderTint(), tint())
}

private fun compositeUnderTint(under: Color, over: Color): Color {
    if (over == Color.Unspecified || over.alpha <= 0f) return under
    if (under == Color.Unspecified || under.alpha <= 0f) return over
    val oa = over.alpha
    val ua = under.alpha * (1f - oa)
    val outA = oa + ua
    if (outA <= 1e-5f) return Color.Unspecified
    val inv = 1f / outA
    return Color(
        red = (over.red * oa + under.red * ua) * inv,
        green = (over.green * oa + under.green * ua) * inv,
        blue = (over.blue * oa + under.blue * ua) * inv,
        alpha = outA,
    )
}

/**
 * 单图层背景来源：正文每帧仅录制一次到单一 [GraphicsLayer]，取样端直接复用该图层并先铺底色，
 * 支持融合滚动边缘模糊顶带（零双录制）。
 */
@Stable
internal class MochiLayerBackdrop(private val background: () -> Color) :
    Backdrop,
    SharedPyramidProvider {
    var graphicsLayer: GraphicsLayer? by mutableStateOf(null)
    var layerCoordinates: LayoutCoordinates? by mutableStateOf(null)
    private var reusableScope: BackdropLayerScope? = null

    // 融合滚动边缘模糊顶带（由 mochiScrollEdgeBlurSource 发布，已 Offscreen 烘焙，零重复模糊）
    internal var topBandLayer: GraphicsLayer? = null
        private set
    internal var topBandBottom: Int = 0
        private set
    internal var topBandEl: Float = 0f
        private set
    internal var topBandEt: Float = 0f
        private set
    internal var topBandInvSx: Float = 1f
        private set
    internal var topBandInvSy: Float = 1f
        private set
    internal var sourceWidth: Float = 0f
        private set
    internal var sourceHeight: Float = 0f
        private set
    internal var captureOffsetY: Float = 0f
        private set
    internal var sourceGeneration: Int = 0
        private set

    override val isCoordinatesDependent: Boolean = true

    override fun activeSharedBackdrop(coordinates: LayoutCoordinates?): MochiLayerBackdrop = this

    internal fun currentBackgroundColor(): Color = background()

    internal fun effectiveSourceWidth(coordsWidth: Float): Float = if (sourceWidth > 0f) min(coordsWidth, sourceWidth) else coordsWidth

    internal fun effectiveSourceHeight(coordsHeight: Float): Float =
        if (sourceHeight > 0f) min(coordsHeight, sourceHeight) else coordsHeight

    internal fun publishSource(
        rawLayer: GraphicsLayer,
        topBand: GraphicsLayer?,
        bandBottom: Int,
        el: Float,
        et: Float,
        invSx: Float,
        invSy: Float,
        @Suppress("UNUSED_PARAMETER") density: Density,
        @Suppress("UNUSED_PARAMETER") layoutDirection: LayoutDirection,
        srcW: Float,
        srcH: Float,
        offsetY: Float = 0f,
    ) {
        if (graphicsLayer !== rawLayer) {
            graphicsLayer = rawLayer
        }
        sourceWidth = srcW
        sourceHeight = srcH
        captureOffsetY = offsetY
        sourceGeneration++
        topBandLayer = topBand
        topBandBottom = bandBottom
        topBandEl = el
        topBandEt = et
        topBandInvSx = invSx
        topBandInvSy = invSy
    }

    internal fun clearTopBandOverlay(expectedLayer: GraphicsLayer? = null) {
        if (expectedLayer != null && topBandLayer !== expectedLayer) return
        topBandLayer = null
        topBandBottom = 0
        topBandEl = 0f
        topBandEt = 0f
        topBandInvSx = 1f
        topBandInvSy = 1f
    }

    internal fun clearSourceLayer(expectedLayer: GraphicsLayer, @Suppress("UNUSED_PARAMETER") context: GraphicsContext?) {
        if (graphicsLayer === expectedLayer) {
            graphicsLayer = null
            sourceWidth = 0f
            sourceHeight = 0f
            captureOffsetY = 0f
            sourceGeneration++
            clearTopBandOverlay()
        }
    }

    internal fun drawBackdropContent(scope: DrawScope, srcW: Float, srcH: Float) {
        val layer = graphicsLayer ?: return
        val bg = background()
        if (bg.alpha > 0f) {
            scope.drawRect(bg, size = Size(srcW, srcH))
        }
        val band = topBandLayer
        val bb = min(topBandBottom, ceil(srcH).toInt())
        if (band != null && bb > 0) {
            if (bb < srcH) {
                scope.clipRect(0f, bb.toFloat(), srcW, srcH) {
                    drawLayer(layer)
                }
            }
            scope.clipRect(0f, 0f, srcW, bb.toFloat()) {
                translate(topBandEl, topBandEt) {
                    if (topBandInvSx == 1f && topBandInvSy == 1f) {
                        drawLayer(band)
                    } else {
                        scale(topBandInvSx, topBandInvSy, Offset.Zero) {
                            drawLayer(band)
                        }
                    }
                }
            }
        } else {
            scope.drawLayer(layer)
        }
    }

    override fun DrawScope.drawBackdrop(density: Density, coordinates: LayoutCoordinates?, layerBlock: (GraphicsLayerScope.() -> Unit)?) {
        if (graphicsLayer == null) return
        val srcCoords = layerCoordinates ?: return
        val dstCoords = coordinates ?: return
        if (!srcCoords.isAttached || !dstCoords.isAttached) return
        val srcSize = srcCoords.size
        if (srcSize.width <= 0 || srcSize.height <= 0) return
        val offset = try {
            srcCoords.localPositionOf(dstCoords, Offset.Zero)
        } catch (_: Throwable) {
            dstCoords.positionInWindow() - srcCoords.positionInWindow()
        }
        val drawW = effectiveSourceWidth(srcSize.width.toFloat())
        val drawH = effectiveSourceHeight(srcSize.height.toFloat())
        withTransform({
            if (layerBlock != null) {
                val scope = reusableScope?.also { it.reset(density, size) }
                    ?: BackdropLayerScope(density, size).also { reusableScope = it }
                scope.layerBlock()
                // `DrawBackdropNode` sits inside `Modifier.graphicsLayer(layerBlock)`, so
                // `offset` already includes translation and transformOrigin pivot shift.
                // Invert only the linear scale/rotation at top-left.
                val sx = scope.scaleX
                val sy = scope.scaleY
                if ((sx != 1f || sy != 1f) && kotlin.math.abs(sx) > 1e-4f && kotlin.math.abs(sy) > 1e-4f) {
                    scale(1f / sx, 1f / sy, Offset.Zero)
                }
                if (scope.rotationZ != 0f) {
                    rotate(-scope.rotationZ, Offset.Zero)
                }
            }
            translate(-offset.x, -(offset.y - captureOffsetY))
        }) {
            drawBackdropContent(this, drawW, drawH)
        }
    }
}

private class BackdropLayerScope(density: Density, size: Size) : GraphicsLayerScope {
    override var density: Float = density.density
    override var fontScale: Float = density.fontScale
    override var size: Size = size
    override var scaleX: Float = 1f
    override var scaleY: Float = 1f
    override var alpha: Float = 1f
    override var translationX: Float = 0f
    override var translationY: Float = 0f
    override var shadowElevation: Float = 0f
    override var ambientShadowColor: Color = Color.Black
    override var spotShadowColor: Color = Color.Black
    override var rotationX: Float = 0f
    override var rotationY: Float = 0f
    override var rotationZ: Float = 0f
    override var cameraDistance: Float = 8f
    override var transformOrigin: TransformOrigin = TransformOrigin.Center
    override var shape: Shape = RectangleShape
    override var clip: Boolean = false
    override var renderEffect: RenderEffect? = null
    override var compositingStrategy: CompositingStrategy = CompositingStrategy.Auto

    fun reset(density: Density, size: Size) {
        this.density = density.density
        this.fontScale = density.fontScale
        this.size = size
        scaleX = 1f
        scaleY = 1f
        alpha = 1f
        translationX = 0f
        translationY = 0f
        shadowElevation = 0f
        rotationX = 0f
        rotationY = 0f
        rotationZ = 0f
        cameraDistance = 8f
        transformOrigin = TransformOrigin.Center
        shape = RectangleShape
        clip = false
        renderEffect = null
        compositingStrategy = CompositingStrategy.Auto
    }
}

/**
 * 纯色背景来源：液态玻璃节点识别后跳过第 0 级、整套模糊金字塔与面色离屏层，在单次收尾 pass 内直接渲染。
 */
@Stable
internal class SolidColorBackdrop(val color: () -> Color) : Backdrop {
    override val isCoordinatesDependent: Boolean = false

    override fun DrawScope.drawBackdrop(density: Density, coordinates: LayoutCoordinates?, layerBlock: (GraphicsLayerScope.() -> Unit)?) {
        drawRect(color())
    }
}

/** 创建基于纯色背景的 [MochiBackdrop]，触发液态玻璃零金字塔单 pass 快路径 */
@Composable
internal fun rememberSolidBackdrop(color: () -> Color): MochiBackdrop {
    val current = rememberUpdatedState(color)
    return remember { MochiBackdrop(SolidColorBackdrop { current.value() }) }
}

/**
 * @param background 录进来源的底色，应等于页面底色。玻璃拿到的背景因此是不透明的，
 *   模糊后透明的地方不会露出栏下面没模糊的内容
 */
@Composable
public fun rememberMochiBackdrop(background: Color = MochiDefaults.groupedBackground()): MochiBackdrop {
    val bg = rememberUpdatedState(background)
    return remember { MochiBackdrop(MochiLayerBackdrop { bg.value }) }
}

private val UnlimitedCaptureHeight: () -> Int = { Int.MAX_VALUE }

/** 把这块内容作为玻璃的背景来源，见 [MochiBackdrop]；null 时什么都不做 */
public fun Modifier.mochiBackdropSource(backdrop: MochiBackdrop?): Modifier = if (backdrop == null) {
    this
} else {
    this.graphicsLayer().then(WindowBackdropSourceElement(backdrop, capture = true, captureMaxHeightPx = UnlimitedCaptureHeight))
}

/**
 * 窗口级按需捕获修饰符：始终保持单一持久 [ModifierNodeElement]，[capture] 翻转（浮层打开/关闭、连续转场）时
 * 保留底层 `GraphicsLayer` 与 [SharedBackdropPyramid] 温态不销毁重建，仅原地切换捕获开关并重绘；
 * 可选 [captureMaxHeightPx] 仅在顶带需要采样时将捕获层裁剪为顶栏条带（大幅降低连续侧推转场的录制与显存开销）。
 */
internal fun Modifier.mochiWindowBackdropSource(
    backdrop: MochiBackdrop?,
    capture: Boolean,
    captureMaxHeightPx: () -> Int = UnlimitedCaptureHeight,
): Modifier = if (backdrop == null) {
    this
} else {
    this.graphicsLayer().then(
        WindowBackdropSourceElement(
            backdrop = backdrop,
            capture = capture,
            captureMaxHeightPx = captureMaxHeightPx,
            captureBottom = false,
        ),
    )
}

/**
 * 底部条带捕获修饰符（如标签栏底下的背景）：仅录制容器底部 `min(h, maxHeightPx())` 高度的条带，
 * 并在 [MochiLayerBackdrop.captureOffsetY] 记录起始纵向偏移，保证消费端零偏差精准采样底栏背后像素。
 */
internal fun Modifier.mochiBottomBackdropSource(backdrop: MochiBackdrop, maxHeightPx: () -> Int): Modifier = this.graphicsLayer().then(
    WindowBackdropSourceElement(
        backdrop = backdrop,
        capture = true,
        captureMaxHeightPx = maxHeightPx,
        captureBottom = true,
    ),
)

private data class WindowBackdropSourceElement(
    val backdrop: MochiBackdrop,
    val capture: Boolean,
    val captureMaxHeightPx: () -> Int,
    val captureBottom: Boolean = false,
) : ModifierNodeElement<WindowBackdropSourceNode>() {
    override fun create(): WindowBackdropSourceNode = WindowBackdropSourceNode(backdrop, capture, captureMaxHeightPx, captureBottom)

    override fun update(node: WindowBackdropSourceNode) {
        val backdropChanged = node.backdrop !== backdrop
        val captureChanged = node.capture != capture
        val maxHeightChanged = node.captureMaxHeightPx !== captureMaxHeightPx
        val bottomChanged = node.captureBottom != captureBottom
        if (backdropChanged) {
            node.detachFromBackdrop()
            node.backdrop = backdrop
        }
        node.capture = capture
        node.captureMaxHeightPx = captureMaxHeightPx
        node.captureBottom = captureBottom
        if (backdropChanged || captureChanged || maxHeightChanged || bottomChanged) {
            node.resetEdgeBlurBindingIfIncompatible()
        }
        if (backdropChanged || captureChanged) {
            if (!capture) {
                node.pauseCapture()
            } else {
                node.syncCoordinatesToBackdrop()
                node.invalidateDraw()
            }
        } else if (capture && (maxHeightChanged || bottomChanged)) {
            node.invalidateDraw()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "mochiBackdropSource"
        properties["capture"] = capture
        properties["captureBottom"] = captureBottom
    }
}

private class WindowBackdropSourceNode(
    var backdrop: MochiBackdrop,
    var capture: Boolean,
    var captureMaxHeightPx: () -> Int,
    var captureBottom: Boolean,
) : Modifier.Node(),
    DrawModifierNode,
    GlobalPositionAwareModifierNode {
    private var captureLayer: GraphicsLayer? = null
    private var lastCoordinates: LayoutCoordinates? = null
    private var boundEdgeBlurHost: ScrollEdgeBlurHost? = null
    private var edgeBlurHostChecked: Boolean = false

    private fun canBindEdgeBlurHost(): Boolean = capture && !captureBottom && captureMaxHeightPx === UnlimitedCaptureHeight

    override fun onAttach() {
        edgeBlurHostChecked = false
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (lastCoordinates !== coordinates) {
            edgeBlurHostChecked = false
        }
        lastCoordinates = coordinates
        val target = backdrop.layer as? MochiLayerBackdrop ?: return
        if (coordinates.isAttached && target.layerCoordinates !== coordinates) {
            target.layerCoordinates = coordinates
        }
    }

    fun syncCoordinatesToBackdrop() {
        val coords = lastCoordinates ?: return
        val target = backdrop.layer as? MochiLayerBackdrop ?: return
        if (coords.isAttached && target.layerCoordinates !== coords) {
            target.layerCoordinates = coords
        }
    }

    fun resetEdgeBlurBindingIfIncompatible() {
        edgeBlurHostChecked = false
        if (!canBindEdgeBlurHost()) {
            unbindEdgeBlurHost()
        }
    }

    private fun unbindEdgeBlurHost() {
        val host = boundEdgeBlurHost ?: return
        boundEdgeBlurHost = null
        val target = backdrop.layer as? MochiLayerBackdrop
        if (target != null) {
            host.unbindBackdrop(target)
        }
    }

    private fun resolveEdgeBlurHost(target: MochiLayerBackdrop): ScrollEdgeBlurHost? {
        val existing = boundEdgeBlurHost
        if (existing != null) {
            if (existing.node.isAttached) return existing
            boundEdgeBlurHost = null
            existing.unbindBackdrop(target)
            edgeBlurHostChecked = false
        }
        if (!isAttached) return null
        // 未找到宿主时允许后续非滚动帧按需重探测，支持动态挂载 mochiScrollEdgeBlur 自动融合；滚动热路径保持跳过避免重复遍历
        if (edgeBlurHostChecked && GlassScroll.active) return null
        edgeBlurHostChecked = true
        val selfCoords = requireLayoutCoordinates()
        var found: ScrollEdgeBlurHost? = null
        traverseDescendants(ScrollEdgeBlurHostKey) { node ->
            val host = node as? ScrollEdgeBlurHost
            if (host != null && host.requireLayoutCoordinates() === selfCoords) {
                found = host
                TraverseDescendantsAction.CancelTraversal
            } else {
                TraverseDescendantsAction.SkipSubtreeAndContinueTraversal
            }
        }
        if (found != null) {
            boundEdgeBlurHost = found
            // 同节点宿主接管单次录制与发布：释放私有录制层前必须先从 target 解绑，彻底杜绝悬空已释放 GraphicsLayer（UAF）
            val ctx = requireGraphicsContext()
            captureLayer?.let { layer ->
                if (target.graphicsLayer === layer) {
                    target.clearSourceLayer(layer, ctx)
                }
                captureLayer = null
                ctx.releaseGraphicsLayer(layer)
            }
            found.bindBackdrop(target)
        }
        return found
    }

    /** 暂停捕获时仅停止录制，保留 captureLayer 与 SharedBackdropPyramid 温态供连续转场即时复用，直到 onDetach 才释放 */
    fun pauseCapture() {
        unbindEdgeBlurHost()
        edgeBlurHostChecked = false
        invalidateDraw()
    }

    fun releaseCaptureLayers() {
        val ctx = if (isAttached) requireGraphicsContext() else null
        val l = captureLayer
        if (l != null) {
            val target = backdrop.layer as? MochiLayerBackdrop
            target?.clearSourceLayer(l, ctx)
            captureLayer = null
            ctx?.releaseGraphicsLayer(l)
        }
    }

    fun detachFromBackdrop() {
        unbindEdgeBlurHost()
        edgeBlurHostChecked = false
        val target = backdrop.layer as? MochiLayerBackdrop
        val coords = lastCoordinates
        if (target != null && coords != null && target.layerCoordinates === coords) {
            target.layerCoordinates = null
        }
        releaseCaptureLayers()
    }

    override fun onDetach() {
        detachFromBackdrop()
        lastCoordinates = null
    }

    override fun ContentDrawScope.draw() {
        val target = backdrop.layer as? MochiLayerBackdrop
        if (!capture || target == null || size.width < 1f || size.height < 1f) {
            unbindEdgeBlurHost()
            drawContent()
            return
        }
        if (canBindEdgeBlurHost()) {
            if (resolveEdgeBlurHost(target) != null) {
                drawContent()
                return
            }
        } else {
            unbindEdgeBlurHost()
        }
        val w = ceil(size.width).toInt()
        val h = ceil(size.height).toInt()
        val maxH = captureMaxHeightPx().coerceAtLeast(1)
        val recH = min(h, maxH)
        val offsetY = if (captureBottom && recH < h) (h - recH).coerceAtLeast(0) else 0
        val ctx = requireGraphicsContext()
        val layer = captureLayer ?: ctx.createGraphicsLayer().also {
            it.clip = true
            captureLayer = it
        }
        if (recH < h) {
            // 条带直录：先正常画到屏幕，再仅录制目标条带（消除二次整屏离屏层）
            drawContent()
            layer.record(IntSize(w, recH)) {
                translate(0f, -offsetY.toFloat()) {
                    clipRect(0f, offsetY.toFloat(), w.toFloat(), (offsetY + recH).toFloat()) {
                        this@draw.drawContent()
                    }
                }
            }
            target.publishSource(
                rawLayer = layer,
                topBand = null,
                bandBottom = 0,
                el = 0f,
                et = 0f,
                invSx = 1f,
                invSy = 1f,
                density = this,
                layoutDirection = layoutDirection,
                srcW = w.toFloat(),
                srcH = recH.toFloat(),
                offsetY = offsetY.toFloat(),
            )
        } else {
            layer.record(IntSize(w, h)) { this@draw.drawContent() }
            target.publishSource(
                rawLayer = layer,
                topBand = null,
                bandBottom = 0,
                el = 0f,
                et = 0f,
                invSx = 1f,
                invSy = 1f,
                density = this,
                layoutDirection = layoutDirection,
                srcW = w.toFloat(),
                srcH = h.toFloat(),
                offsetY = 0f,
            )
            drawLayer(layer)
        }
    }
}

/**
 * 顶栏按钮要的背景来源：主题的栏按钮是玻璃（[ui.feice.mochi.theme.MochiMaterials.controlGlass]）时才录，否则 null（不多录一层）。
 * 自己用「懒加载列表 + MochiTitleBar」排页面时，列表加 `Modifier.mochiBackdropSource(它)`、MochiTitleBar 传 `backdrop = 它`；
 * 标题脚手架已经接好
 */
@Composable
public fun rememberMochiBarBackdrop(background: Color = MochiDefaults.groupedBackground()): MochiBackdrop? =
    if (glassOn(GlassRole.Control)) rememberMochiBackdrop(background) else null

/** 浮在内容上的玻璃从这里拿背景来源；null 时玻璃按材质的 fallback 画纯色 */
public val LocalMochiBackdrop: androidx.compose.runtime.ProvidableCompositionLocal<MochiBackdrop?> =
    staticCompositionLocalOf { null }

/** 玻璃取样用的两份背景：本体和降采样面色读的那份（见 [GlassBody]） */
@Stable
internal class GlassSource(
    val layer: Backdrop,
    val face: Backdrop,
    val demand: WindowBackdropDemand? = null,
    val epochProvider: (() -> Long)? = null,
) {
    override fun equals(other: Any?): Boolean =
        other is GlassSource &&
            layer == other.layer &&
            face == other.face &&
            demand === other.demand &&
            epochProvider === other.epochProvider

    override fun hashCode(): Int {
        var result = layer.hashCode()
        result = 31 * result + face.hashCode()
        result = 31 * result + (demand?.hashCode() ?: 0)
        result = 31 * result + (epochProvider?.hashCode() ?: 0)
        return result
    }
}

/** The display keeps its layer while no window overlay needs a copy. */
@Stable
internal class WindowBackdropDemand {
    private var readers by mutableIntStateOf(0)
    val hasReaders: Boolean get() = readers > 0

    fun acquire() {
        readers++
    }

    fun release() {
        readers--
    }
}

/**
 * 玻璃取样用的几份背景，合在一个 [LocalGlassSources] 里传；谁提供谁只改自己那一项（`copy(bar = …)`）。
 * 页面自己的来源仍是公开的 [LocalMochiBackdrop]（应用接入用它），不在这里。
 *
 * - [window]：窗口层面「浮层底下」的内容。最外层的 MochiNavHost 录整页提供它，每个浮层再叠上自己的内容传给从它里面打开的浮层
 *   （面板里点开的菜单能透出面板）。只给浮层用：页面里的玻璃取样它会取到自己
 * - [page]：标题脚手架、标签页脚手架给顶栏录的正文，也给从正文里打开的浮层当后备取样来源（见 [overlayBackdropSource]）
 * - [overlay]：当前浮层（菜单、警告框、面板）的玻璃取样的那份：打开这个浮层时它底下的内容
 * - [bar]：栏里的玻璃取样的那份：栏自己的底色（滚动边缘渐隐）叠在背景来源上面，见 MochiTitleBar
 */
@Immutable
internal data class GlassSources(
    val window: GlassSource? = null,
    val page: MochiBackdrop? = null,
    val overlay: GlassSource? = null,
    val bar: GlassSource? = null,
)

internal val LocalGlassSources: androidx.compose.runtime.ProvidableCompositionLocal<GlassSources> =
    staticCompositionLocalOf { GlassSources() }

/**
 * 浮层（菜单、警告框、面板）底下的内容：通常是最外层 MochiNavHost 录的整页。导航主机不录整页时
 * （`MochiNavHost(windowGlass = false)`，页面里有 WebView），退回到打开浮层那一处页面的背景来源（[LocalMochiBackdrop]），
 * 页面自己用截图做的来源也能让菜单是玻璃；再没有就用标题脚手架录的正文（[GlassSources.page]），都没有才画纯色
 */
@Composable
internal fun overlayBackdropSource(): GlassSource? {
    val sources = LocalGlassSources.current
    return sources.window ?: LocalMochiBackdrop.current?.source ?: sources.page?.source
}

/** 栏里的按钮、搜索框取样的背景：有栏底色的叠加版就用它，否则用背景来源本身 */
@Composable
internal fun barGlassSource(): GlassSource? = LocalGlassSources.current.bar ?: LocalMochiBackdrop.current?.source
