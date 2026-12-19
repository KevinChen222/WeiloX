package com.amplayer.navidrome.core.designsystem.mochi

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.platform.InspectorInfo
import kotlin.math.min
import ui.feice.mochi.basic.MochiPreviewOcclusionSpec
import ui.feice.mochi.basic.MochiRoundedOccluder
import ui.feice.mochi.basic.MochiTopFeatherOccluder

/**
 * Chrome layer category for [PreviewChromeOccluderRegistry] rounded capsule entries.
 */
enum class PreviewChromeOccluderZone {
    /** Bottom floating chrome pills/circles (MiniPlayer bar, primary tab capsule, search circle). */
    BOTTOM_CAPSULE,

    /** Top floating chrome pills/circles (Back glass circle, Sort glass pill, Detail action capsule). */
    TOP_CAPSULE,
}

private data class CapsuleOccluderEntry(
    val zone: PreviewChromeOccluderZone,
    val boundsProvider: () -> Rect?,
    val cornerRadiusPxProvider: (Rect) -> Float,
    val alphaProvider: () -> Float,
)

private data class TopFeatherOccluderEntry(
    val boundsProvider: () -> Rect?,
    val solidFraction: Float,
    val alphaProvider: () -> Float,
)

/**
 * Zero-recomposition, zero-idle-cost registry of live window-space chrome occluders (bottom
 * MiniPlayer & TabBar capsules, top progressive blur band, and top glass navigation pills).
 *
 * Chrome composables store only a [LayoutCoordinates] reference on placement; window coordinates
 * are resolved strictly on demand once when a floating album preview menu opens via
 * [snapshotOcclusionSpec].
 */
@Stable
class PreviewChromeOccluderRegistry {
    private val capsuleEntries = LinkedHashMap<Any, CapsuleOccluderEntry>()
    private val topFeatherEntries = LinkedHashMap<Any, TopFeatherOccluderEntry>()

    fun registerCapsule(
        token: Any,
        zone: PreviewChromeOccluderZone,
        coordinates: LayoutCoordinates,
        cornerRadiusPxProvider: (Rect) -> Float = { min(it.width, it.height) * 0.5f },
        alphaProvider: () -> Float = { 1f },
    ) {
        capsuleEntries[token] = CapsuleOccluderEntry(
            zone = zone,
            boundsProvider = { coordinates.takeIf { it.isAttached }?.boundsInWindow() },
            cornerRadiusPxProvider = cornerRadiusPxProvider,
            alphaProvider = alphaProvider,
        )
    }

    internal fun registerCapsuleBounds(
        token: Any,
        zone: PreviewChromeOccluderZone,
        boundsProvider: () -> Rect?,
        cornerRadiusPxProvider: (Rect) -> Float = { min(it.width, it.height) * 0.5f },
        alphaProvider: () -> Float = { 1f },
    ) {
        capsuleEntries[token] = CapsuleOccluderEntry(
            zone = zone,
            boundsProvider = boundsProvider,
            cornerRadiusPxProvider = cornerRadiusPxProvider,
            alphaProvider = alphaProvider,
        )
    }

    fun registerTopFeather(
        token: Any,
        coordinates: LayoutCoordinates,
        solidFraction: Float = DEFAULT_TOP_FEATHER_SOLID_FRACTION,
        alphaProvider: () -> Float = { 1f },
    ) {
        topFeatherEntries[token] = TopFeatherOccluderEntry(
            boundsProvider = { coordinates.takeIf { it.isAttached }?.boundsInWindow() },
            solidFraction = solidFraction.coerceIn(0f, 0.9f),
            alphaProvider = alphaProvider,
        )
    }

    internal fun registerTopFeatherBounds(
        token: Any,
        boundsProvider: () -> Rect?,
        solidFraction: Float = DEFAULT_TOP_FEATHER_SOLID_FRACTION,
        alphaProvider: () -> Float = { 1f },
    ) {
        topFeatherEntries[token] = TopFeatherOccluderEntry(
            boundsProvider = boundsProvider,
            solidFraction = solidFraction.coerceIn(0f, 0.9f),
            alphaProvider = alphaProvider,
        )
    }

    fun unregister(token: Any) {
        capsuleEntries.remove(token)
        topFeatherEntries.remove(token)
    }

    /**
     * Resolves an immutable snapshot of all currently visible on-screen chrome occluders in
     * Android Window pixel coordinates.
     */
    fun snapshotOcclusionSpec(
        windowWidthPx: Float = Float.POSITIVE_INFINITY,
    ): MochiPreviewOcclusionSpec {
        val safeWindowW = if (windowWidthPx.isFinite() && windowWidthPx > 0f) {
            windowWidthPx
        } else {
            Float.POSITIVE_INFINITY
        }

        val bottomCapsules = ArrayList<MochiRoundedOccluder>(4)
        val topCapsules = ArrayList<MochiRoundedOccluder>(4)

        for (entry in capsuleEntries.values) {
            val alpha = entry.alphaProvider()
            if (!alpha.isFinite() || alpha <= MIN_VISIBLE_OCCLUDER_ALPHA) continue
            val bounds = entry.boundsProvider() ?: continue
            if (!isVisibleInWindow(bounds, safeWindowW)) continue
            val maxR = min(bounds.width, bounds.height) * 0.5f
            val rawR = entry.cornerRadiusPxProvider(bounds)
            val cornerR = if (rawR.isFinite()) rawR.coerceIn(0f, maxR) else maxR
            val occluder = MochiRoundedOccluder(
                boundsInWindow = bounds,
                cornerRadiusPx = cornerR,
            )
            when (entry.zone) {
                PreviewChromeOccluderZone.BOTTOM_CAPSULE -> bottomCapsules.add(occluder)
                PreviewChromeOccluderZone.TOP_CAPSULE -> topCapsules.add(occluder)
            }
        }

        var activeTopFeather: MochiTopFeatherOccluder? = null
        for (entry in topFeatherEntries.values) {
            val alpha = entry.alphaProvider()
            if (!alpha.isFinite() || alpha <= MIN_VISIBLE_OCCLUDER_ALPHA) continue
            val bounds = entry.boundsProvider() ?: continue
            if (!isVisibleInWindow(bounds, safeWindowW)) continue
            val solidEndY = bounds.top + bounds.height * entry.solidFraction
            val fadeEndY = bounds.bottom
            if (fadeEndY > 0.5f) {
                activeTopFeather = MochiTopFeatherOccluder(
                    solidEndYPx = solidEndY,
                    fadeEndYPx = fadeEndY,
                )
            }
        }

        return MochiPreviewOcclusionSpec(
            bottomCapsules = bottomCapsules,
            topCapsules = topCapsules,
            topFeather = activeTopFeather,
        )
    }

    private fun isVisibleInWindow(bounds: Rect, windowWidthPx: Float): Boolean {
        if (bounds.isEmpty || bounds.width <= 1f || bounds.height <= 1f) return false
        if (!bounds.left.isFinite() || !bounds.top.isFinite() ||
            !bounds.right.isFinite() || !bounds.bottom.isFinite()
        ) {
            return false
        }
        return bounds.right > 0f && bounds.left < windowWidthPx
    }

    companion object {
        const val DEFAULT_TOP_FEATHER_SOLID_FRACTION: Float = 0.28f
        private const val MIN_VISIBLE_OCCLUDER_ALPHA: Float = 0.05f
    }
}

val LocalPreviewChromeOccluders: ProvidableCompositionLocal<PreviewChromeOccluderRegistry?> =
    staticCompositionLocalOf { null }

/**
 * Registers this composable's live window-space rounded capsule bounds with
 * [LocalPreviewChromeOccluders] so floating album preview cards glide smoothly behind it.
 */
fun Modifier.previewChromeCapsuleOccluder(
    zone: PreviewChromeOccluderZone,
    enabled: Boolean = true,
    alphaProvider: () -> Float = { 1f },
    cornerRadiusPxProvider: (Rect) -> Float = { min(it.width, it.height) * 0.5f },
): Modifier = this then PreviewChromeCapsuleOccluderElement(
    zone = zone,
    enabled = enabled,
    alphaProvider = alphaProvider,
    cornerRadiusPxProvider = cornerRadiusPxProvider,
)

/**
 * Registers this top progressive blur / pinned header bar's live window-space vertical band with
 * [LocalPreviewChromeOccluders] so top-row album previews dissolve smoothly behind it.
 */
fun Modifier.previewChromeTopFeatherOccluder(
    enabled: Boolean = true,
    solidFraction: Float = PreviewChromeOccluderRegistry.DEFAULT_TOP_FEATHER_SOLID_FRACTION,
    alphaProvider: () -> Float = { 1f },
): Modifier = this then PreviewChromeTopFeatherOccluderElement(
    enabled = enabled,
    solidFraction = solidFraction,
    alphaProvider = alphaProvider,
)

private class PreviewChromeCapsuleOccluderElement(
    private val zone: PreviewChromeOccluderZone,
    private val enabled: Boolean,
    private val alphaProvider: () -> Float,
    private val cornerRadiusPxProvider: (Rect) -> Float,
) : ModifierNodeElement<PreviewChromeCapsuleOccluderNode>() {

    override fun create(): PreviewChromeCapsuleOccluderNode = PreviewChromeCapsuleOccluderNode(
        zone = zone,
        enabled = enabled,
        alphaProvider = alphaProvider,
        cornerRadiusPxProvider = cornerRadiusPxProvider,
    )

    override fun update(node: PreviewChromeCapsuleOccluderNode) {
        node.update(
            zone = zone,
            enabled = enabled,
            alphaProvider = alphaProvider,
            cornerRadiusPxProvider = cornerRadiusPxProvider,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "previewChromeCapsuleOccluder"
        properties["zone"] = zone
        properties["enabled"] = enabled
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PreviewChromeCapsuleOccluderElement) return false
        return zone == other.zone &&
            enabled == other.enabled &&
            alphaProvider === other.alphaProvider &&
            cornerRadiusPxProvider === other.cornerRadiusPxProvider
    }

    override fun hashCode(): Int {
        var result = zone.hashCode()
        result = 31 * result + enabled.hashCode()
        result = 31 * result + System.identityHashCode(alphaProvider)
        result = 31 * result + System.identityHashCode(cornerRadiusPxProvider)
        return result
    }
}

private class PreviewChromeCapsuleOccluderNode(
    private var zone: PreviewChromeOccluderZone,
    private var enabled: Boolean,
    private var alphaProvider: () -> Float,
    private var cornerRadiusPxProvider: (Rect) -> Float,
) : Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    LayoutAwareModifierNode,
    ObserverModifierNode {

    private var observedRegistry: PreviewChromeOccluderRegistry? = null
    private var registeredRegistry: PreviewChromeOccluderRegistry? = null
    private var latestCoordinates: LayoutCoordinates? = null
    private var registeredCoordinates: LayoutCoordinates? = null
    private var isRegistered: Boolean = false

    private fun refreshObservedRegistry() {
        observeReads {
            observedRegistry = currentValueOf(LocalPreviewChromeOccluders)
        }
    }

    override fun onAttach() {
        refreshObservedRegistry()
        syncRegistration(force = true)
    }

    override fun onObservedReadsChanged() {
        refreshObservedRegistry()
        syncRegistration(force = true)
    }

    fun update(
        zone: PreviewChromeOccluderZone,
        enabled: Boolean,
        alphaProvider: () -> Float,
        cornerRadiusPxProvider: (Rect) -> Float,
    ) {
        val changed = this.zone != zone ||
            this.enabled != enabled ||
            this.alphaProvider !== alphaProvider ||
            this.cornerRadiusPxProvider !== cornerRadiusPxProvider
        this.zone = zone
        this.enabled = enabled
        this.alphaProvider = alphaProvider
        this.cornerRadiusPxProvider = cornerRadiusPxProvider
        syncRegistration(force = changed)
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        latestCoordinates = coordinates
        if (
            enabled &&
            isRegistered &&
            registeredCoordinates === coordinates &&
            registeredRegistry === observedRegistry &&
            coordinates.isAttached
        ) {
            return
        }
        syncRegistration(force = false)
    }

    override fun onDetach() {
        registeredRegistry?.unregister(this)
        observedRegistry = null
        registeredRegistry = null
        latestCoordinates = null
        registeredCoordinates = null
        isRegistered = false
    }

    private fun syncRegistration(force: Boolean) {
        if (!isAttached) return
        val registry = observedRegistry
        if (registeredRegistry !== registry) {
            registeredRegistry?.unregister(this)
            registeredRegistry = registry
            registeredCoordinates = null
            isRegistered = false
        }
        val coords = latestCoordinates?.takeIf { it.isAttached }
        if (enabled && registry != null && coords != null) {
            if (!force && isRegistered && registeredCoordinates === coords) return
            registry.registerCapsule(
                token = this,
                zone = zone,
                coordinates = coords,
                cornerRadiusPxProvider = cornerRadiusPxProvider,
                alphaProvider = alphaProvider,
            )
            registeredCoordinates = coords
            isRegistered = true
        } else {
            if (isRegistered) {
                registry?.unregister(this)
            }
            registeredCoordinates = null
            isRegistered = false
        }
    }
}

private class PreviewChromeTopFeatherOccluderElement(
    private val enabled: Boolean,
    private val solidFraction: Float,
    private val alphaProvider: () -> Float,
) : ModifierNodeElement<PreviewChromeTopFeatherOccluderNode>() {

    override fun create(): PreviewChromeTopFeatherOccluderNode = PreviewChromeTopFeatherOccluderNode(
        enabled = enabled,
        solidFraction = solidFraction,
        alphaProvider = alphaProvider,
    )

    override fun update(node: PreviewChromeTopFeatherOccluderNode) {
        node.update(
            enabled = enabled,
            solidFraction = solidFraction,
            alphaProvider = alphaProvider,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "previewChromeTopFeatherOccluder"
        properties["enabled"] = enabled
        properties["solidFraction"] = solidFraction
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PreviewChromeTopFeatherOccluderElement) return false
        return enabled == other.enabled &&
            solidFraction == other.solidFraction &&
            alphaProvider === other.alphaProvider
    }

    override fun hashCode(): Int {
        var result = enabled.hashCode()
        result = 31 * result + solidFraction.hashCode()
        result = 31 * result + System.identityHashCode(alphaProvider)
        return result
    }
}

private class PreviewChromeTopFeatherOccluderNode(
    private var enabled: Boolean,
    private var solidFraction: Float,
    private var alphaProvider: () -> Float,
) : Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    LayoutAwareModifierNode,
    ObserverModifierNode {

    private var observedRegistry: PreviewChromeOccluderRegistry? = null
    private var registeredRegistry: PreviewChromeOccluderRegistry? = null
    private var latestCoordinates: LayoutCoordinates? = null
    private var registeredCoordinates: LayoutCoordinates? = null
    private var isRegistered: Boolean = false

    private fun refreshObservedRegistry() {
        observeReads {
            observedRegistry = currentValueOf(LocalPreviewChromeOccluders)
        }
    }

    override fun onAttach() {
        refreshObservedRegistry()
        syncRegistration(force = true)
    }

    override fun onObservedReadsChanged() {
        refreshObservedRegistry()
        syncRegistration(force = true)
    }

    fun update(
        enabled: Boolean,
        solidFraction: Float,
        alphaProvider: () -> Float,
    ) {
        val changed = this.enabled != enabled ||
            this.solidFraction != solidFraction ||
            this.alphaProvider !== alphaProvider
        this.enabled = enabled
        this.solidFraction = solidFraction
        this.alphaProvider = alphaProvider
        syncRegistration(force = changed)
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        latestCoordinates = coordinates
        if (
            enabled &&
            isRegistered &&
            registeredCoordinates === coordinates &&
            registeredRegistry === observedRegistry &&
            coordinates.isAttached
        ) {
            return
        }
        syncRegistration(force = false)
    }

    override fun onDetach() {
        registeredRegistry?.unregister(this)
        observedRegistry = null
        registeredRegistry = null
        latestCoordinates = null
        registeredCoordinates = null
        isRegistered = false
    }

    private fun syncRegistration(force: Boolean) {
        if (!isAttached) return
        val registry = observedRegistry
        if (registeredRegistry !== registry) {
            registeredRegistry?.unregister(this)
            registeredRegistry = registry
            registeredCoordinates = null
            isRegistered = false
        }
        val coords = latestCoordinates?.takeIf { it.isAttached }
        if (enabled && registry != null && coords != null) {
            if (!force && isRegistered && registeredCoordinates === coords) return
            registry.registerTopFeather(
                token = this,
                coordinates = coords,
                solidFraction = solidFraction,
                alphaProvider = alphaProvider,
            )
            registeredCoordinates = coords
            isRegistered = true
        } else {
            if (isRegistered) {
                registry?.unregister(this)
            }
            registeredCoordinates = null
            isRegistered = false
        }
    }
}
