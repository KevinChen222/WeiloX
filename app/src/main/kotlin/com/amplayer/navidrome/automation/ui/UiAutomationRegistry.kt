package com.amplayer.navidrome.automation.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmLargeTitleCollapseState
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.PlayerSheetState
import com.amplayer.navidrome.ui.ServerSessionViewModel
import com.amplayer.navidrome.ui.UiSettingsViewModel
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BrowseNavigator
import com.amplayer.navidrome.ui.navigation.BrowseScrollAnchor
import com.amplayer.navidrome.ui.navigation.MochiCardExpandRegistry
import com.amplayer.navidrome.ui.player.NowPlayingUiController
import com.amplayer.navidrome.ui.settings.SettingsSheetController
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

internal class RegisteredUiTarget(
    val token: Long,
    val targetId: String,
    val role: String,
    val label: String?,
    val dataId: String?,
    val entryId: String?,
    val occurrence: Int?,
    val enabled: Boolean,
    val checked: Boolean?,
    val selected: Boolean?,
    val value: String? = null,
    val interactive: Boolean,
    val onClick: (() -> Unit)?,
    val onLongClick: (() -> Unit)?,
    val onSetSlider: ((Float) -> Unit)?,
    val onInputText: ((String) -> Unit)?,
    initialBoundsPx: Rect? = null,
) {
    @Volatile var cachedBoundsPx: Rect? = initialBoundsPx
    @Volatile var coordinates: LayoutCoordinates? = null
    val boundsPx: Rect?
        get() {
            val live = coordinates?.let { c ->
                try {
                    if (c.isAttached) c.boundsInRoot() else null
                } catch (_: IllegalStateException) {
                    null
                }
            }?.takeIf { it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite() }
            if (live != null) {
                cachedBoundsPx = live
                return live
            }
            return cachedBoundsPx
        }
}

internal data class RegisteredScrollContainer(
    val containerId: String,
    val listState: LazyListState? = null,
    val gridState: LazyGridState? = null,
    val scrollState: ScrollState? = null,
    val scrollAnchor: BrowseScrollAnchor? = null,
    val collapseState: AmLargeTitleCollapseState? = null,
    val collapseStartDp: Float = DEFAULT_COLLAPSE_START_DP,
    val pinThresholdDp: Float = DEFAULT_PIN_THRESHOLD_DP,
    val collapseEndDp: Float = DEFAULT_COLLAPSE_END_DP,
) {
    companion object {
        const val DEFAULT_COLLAPSE_START_DP: Float = 28f
        const val DEFAULT_PIN_THRESHOLD_DP: Float = 38f
        const val DEFAULT_COLLAPSE_END_DP: Float = 46f
    }
}

internal data class RegisteredLocalOverlay(
    val token: Long,
    val overlayId: String,
    val occludedTargetPrefix: String,
    val onBack: () -> Unit,
    val allowedTargetPrefixes: List<String> = emptyList(),
)

@Stable
internal class ServersAutomationController {
    var pendingPluginDetailId: String? by mutableStateOf(null)
    var activePluginDetailId: String? by mutableStateOf(null)
    var currentSubPageRouteKey: String by mutableStateOf("overview")
    var dismissSubPageEpoch: Int by mutableIntStateOf(0)
        private set

    fun requestOpenPluginDetail(pluginId: String) {
        pendingPluginDetailId = pluginId
    }

    fun requestBackToOverview() {
        pendingPluginDetailId = null
        dismissSubPageEpoch += 1
    }

    fun syncSubPage(routeKey: String, pluginDetailId: String?) {
        currentSubPageRouteKey = routeKey
        activePluginDetailId = pluginDetailId
        if (pendingPluginDetailId != null && pendingPluginDetailId == pluginDetailId) {
            pendingPluginDetailId = null
        }
    }
}

internal class AppShellAutomationBindings(
    val navState: AppShellNavigationState,
    val playerSheetState: PlayerSheetState,
    val settingsSheetController: SettingsSheetController,
    val nowPlayingUiController: NowPlayingUiController,
    val contextMenuState: AmContextMenuState,
    val serversController: ServersAutomationController,
    val browseNavigator: BrowseNavigator,
    val libraryBrowseViewModel: LibraryBrowseViewModel,
    val serverSessionViewModel: ServerSessionViewModel,
    val uiSettingsViewModel: UiSettingsViewModel,
    val downloadsViewModel: DownloadsViewModel,
    val isWideLayout: Boolean,
    val densityProvider: () -> Float,
    val viewportHeightPxProvider: () -> Float,
    val topInsetPxProvider: () -> Float,
    val bottomInsetPxProvider: () -> Float,
    val imeInsetPxProvider: () -> Float,
    val isModalSettledProvider: () -> Boolean = { true },
    val mochiCardExpandRegistry: MochiCardExpandRegistry? = null,
    val albumZoomController: AlbumZoomController? = null,
)

@Singleton
class UiAutomationRegistry @Inject constructor() {

    private val revisionCounter = AtomicLong(1L)
    private val nextTokenCounter = AtomicLong(1L)
    private val targets = ConcurrentHashMap<Long, RegisteredUiTarget>()
    private val scrollContainers = ConcurrentHashMap<String, RegisteredScrollContainer>()
    private val localOverlays = CopyOnWriteArrayList<RegisteredLocalOverlay>()

    @Volatile
    internal var bindings: AppShellAutomationBindings? = null
        private set

    @Volatile internal var openSourceLicenseItems: List<AutomationLicenseEntry> = emptyList()
    @Volatile internal var lyricsTelemetry: AutomationLyricsTelemetry = AutomationLyricsTelemetry()
    @Volatile internal var effectiveReduceMotion: Boolean? = null

    fun activeOverlayOrNull(): String? = bindings?.let { resolveActiveOverlayId(it, this) } ?: topLocalOverlay()?.overlayId

    val currentRevision: Long get() = revisionCounter.get()
    val currentRevisionTag: String get() = "r${revisionCounter.get()}"
    val isAttached: Boolean get() = bindings != null

    fun currentRouteOrNull(): String? = bindings?.let { resolveHostPage(it).currentPage }
    fun currentArtistPageStyleOrNull(): String? = bindings?.uiSettingsViewModel?.artistPageStyle?.value?.wireKey
    fun bumpRevision(): Long = revisionCounter.incrementAndGet()

    internal fun bindShell(newBindings: AppShellAutomationBindings) {
        bindings = newBindings
        bumpRevision()
    }

    internal fun unbindShell(expected: AppShellAutomationBindings) {
        if (bindings === expected) {
            bindings = null
            effectiveReduceMotion = null
            bumpRevision()
        }
    }

    internal fun nextToken(): Long = nextTokenCounter.incrementAndGet()

    internal fun registerTarget(target: RegisteredUiTarget) {
        targets[target.token] = target
    }

    internal fun unregisterTarget(token: Long) {
        targets.remove(token)
    }

    internal fun snapshotTargets(): List<RegisteredUiTarget> = targets.values.toList()

    internal fun findTargetsById(targetId: String): List<RegisteredUiTarget> =
        targets.values.filter { it.targetId == targetId }

    internal fun registerScrollContainer(container: RegisteredScrollContainer) {
        scrollContainers[container.containerId] = container
    }

    internal fun unregisterScrollContainer(containerId: String, expected: RegisteredScrollContainer) {
        scrollContainers.remove(containerId, expected)
    }

    internal fun findScrollContainer(containerId: String): RegisteredScrollContainer? =
        scrollContainers[containerId]

    internal fun snapshotScrollContainers(): Map<String, RegisteredScrollContainer> =
        scrollContainers.toMap()

    internal fun registerLocalOverlay(overlay: RegisteredLocalOverlay) {
        localOverlays.add(overlay)
        bumpRevision()
    }

    internal fun unregisterLocalOverlay(overlay: RegisteredLocalOverlay) {
        if (localOverlays.remove(overlay)) bumpRevision()
    }

    internal fun topLocalOverlay(): RegisteredLocalOverlay? = localOverlays.lastOrNull()

    internal fun occludingOverlayFor(targetId: String): RegisteredLocalOverlay? =
        localOverlays.lastOrNull { overlay ->
            val scope = overlay.occludedTargetPrefix.trimEnd('.')
            val underScope = scope == "*" || (scope.isNotEmpty() && (targetId == scope || targetId.startsWith("$scope.")))
            val insideOverlay = targetId == overlay.overlayId ||
                targetId.startsWith("${overlay.overlayId}.") ||
                overlay.allowedTargetPrefixes.any { prefix ->
                    if (prefix.endsWith(".") || prefix.endsWith("_")) targetId.startsWith(prefix)
                    else targetId == prefix || targetId.startsWith("$prefix.")
                }
            underScope && !insideOverlay
        }

    internal fun clearForTesting() {
        bindings = null
        targets.clear()
        scrollContainers.clear()
        localOverlays.clear()
        openSourceLicenseItems = emptyList()
        lyricsTelemetry = AutomationLyricsTelemetry()
        effectiveReduceMotion = null
        revisionCounter.set(1L)
    }
}

val LocalUiAutomationRegistry = staticCompositionLocalOf<UiAutomationRegistry?> { null }

internal val LocalServersAutomationController = staticCompositionLocalOf<ServersAutomationController?> { null }

@Composable
internal fun RegisterAutomationScrollContainer(
    containerId: String,
    aliasId: String? = null,
    listState: LazyListState? = null,
    gridState: LazyGridState? = null,
    scrollState: ScrollState? = null,
    scrollAnchor: BrowseScrollAnchor? = null,
    collapseState: AmLargeTitleCollapseState? = null,
    collapseStartDp: Float = RegisteredScrollContainer.DEFAULT_COLLAPSE_START_DP,
    pinThresholdDp: Float = RegisteredScrollContainer.DEFAULT_PIN_THRESHOLD_DP,
    collapseEndDp: Float = RegisteredScrollContainer.DEFAULT_COLLAPSE_END_DP,
) {
    val registry = LocalUiAutomationRegistry.current ?: return
    val container = remember(
        containerId,
        listState,
        gridState,
        scrollState,
        scrollAnchor,
        collapseState,
        collapseStartDp,
        pinThresholdDp,
        collapseEndDp,
    ) {
        RegisteredScrollContainer(
            containerId = containerId,
            listState = listState,
            gridState = gridState,
            scrollState = scrollState,
            scrollAnchor = scrollAnchor,
            collapseState = collapseState,
            collapseStartDp = collapseStartDp,
            pinThresholdDp = pinThresholdDp,
            collapseEndDp = collapseEndDp,
        )
    }
    DisposableEffect(registry, container, aliasId) {
        registry.registerScrollContainer(container)
        val aliasContainer = aliasId?.takeIf { it != containerId }?.let { container.copy(containerId = it) }
        if (aliasContainer != null) {
            registry.registerScrollContainer(aliasContainer)
        }
        onDispose {
            registry.unregisterScrollContainer(container.containerId, container)
            if (aliasContainer != null) {
                registry.unregisterScrollContainer(aliasContainer.containerId, aliasContainer)
            }
        }
    }
}

internal fun computeOneBasedOccurrences(ids: List<String>): IntArray {
    val counts = HashMap<String, Int>(ids.size * 2)
    return IntArray(ids.size) { index ->
        val id = ids[index]
        val next = (counts[id] ?: 0) + 1
        counts[id] = next
        next
    }
}

/**
 * Convenience overload tagging a UI element using a built-in [AutomationTargetType].
 */
fun Modifier.automationTarget(
    id: String,
    type: AutomationTargetType = AutomationTargetType.CUSTOM,
    label: String? = null,
    dataId: String? = null,
    entryId: String? = null,
    occurrence: Int? = null,
    enabled: Boolean = true,
    checked: Boolean? = null,
    selected: Boolean? = null,
    value: String? = null,
    interactive: Boolean = true,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onSetSlider: ((Float) -> Unit)? = null,
    onInputText: ((String) -> Unit)? = null,
): Modifier = uiAutomationTarget(
    targetId = id,
    role = type.wireName,
    label = label,
    dataId = dataId,
    entryId = entryId,
    occurrence = occurrence,
    enabled = enabled,
    checked = checked,
    selected = selected,
    value = value,
    interactive = interactive,
    onClick = onClick,
    onLongClick = onLongClick,
    onSetSlider = onSetSlider,
    onInputText = onInputText,
)

/**
 * Zero-recomposition target registration modifier backed by [ModifierNodeElement] and
 * [GlobalPositionAwareModifierNode]. Bounds are written to a volatile field without Snapshot state
 * mutations so scrolling never triggers recomposition or frame callbacks.
 */
fun Modifier.uiAutomationTarget(
    targetId: String,
    role: String = "button",
    label: String? = null,
    dataId: String? = null,
    entryId: String? = null,
    occurrence: Int? = null,
    enabled: Boolean = true,
    checked: Boolean? = null,
    selected: Boolean? = null,
    value: String? = null,
    interactive: Boolean = true,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onSetSlider: ((Float) -> Unit)? = null,
    onInputText: ((String) -> Unit)? = null,
): Modifier = this then UiAutomationTargetElement(
    targetId = targetId,
    role = role,
    label = label,
    dataId = dataId,
    entryId = entryId,
    occurrence = occurrence,
    enabled = enabled,
    checked = checked,
    selected = selected,
    value = value,
    interactive = interactive,
    onClick = onClick,
    onLongClick = onLongClick,
    onSetSlider = onSetSlider,
    onInputText = onInputText,
)

private data class UiAutomationTargetElement(
    val targetId: String,
    val role: String,
    val label: String?,
    val dataId: String?,
    val entryId: String?,
    val occurrence: Int?,
    val enabled: Boolean,
    val checked: Boolean?,
    val selected: Boolean?,
    val value: String?,
    val interactive: Boolean,
    val onClick: (() -> Unit)?,
    val onLongClick: (() -> Unit)?,
    val onSetSlider: ((Float) -> Unit)?,
    val onInputText: ((String) -> Unit)?,
) : ModifierNodeElement<UiAutomationTargetNode>() {

    override fun create(): UiAutomationTargetNode = UiAutomationTargetNode(this)

    override fun update(node: UiAutomationTargetNode) {
        node.updateSpec(this)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "uiAutomationTarget"
        properties["targetId"] = targetId
        properties["role"] = role
        properties["entryId"] = entryId
        properties["occurrence"] = occurrence
    }
}

private class UiAutomationTargetNode(
    private var spec: UiAutomationTargetElement,
) : Modifier.Node(),
    GlobalPositionAwareModifierNode,
    CompositionLocalConsumerModifierNode {

    private var registry: UiAutomationRegistry? = null
    private var token: Long = 0L
    private var entry: RegisteredUiTarget? = null
    private var lastBoundsPx: Rect? = null
    private var lastCoordinates: LayoutCoordinates? = null

    override fun onAttach() {
        val activeRegistry = currentValueOf(LocalUiAutomationRegistry) ?: return
        registry = activeRegistry
        token = activeRegistry.nextToken()
        publishEntry(activeRegistry)
    }

    override fun onDetach() {
        entry?.coordinates = null
        registry?.let { if (token != 0L) it.unregisterTarget(token) }
        entry = null; registry = null; token = 0L; lastBoundsPx = null; lastCoordinates = null
    }

    fun updateSpec(next: UiAutomationTargetElement) {
        spec = next
        val activeRegistry = registry ?: return
        if (token != 0L) publishEntry(activeRegistry)
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        lastCoordinates = coordinates
        entry?.coordinates = coordinates
        val rect = coordinates.boundsInRoot()
        if (rect.left.isFinite() && rect.top.isFinite() && rect.right.isFinite() && rect.bottom.isFinite()) {
            lastBoundsPx = rect
            entry?.cachedBoundsPx = rect
        }
    }

    private fun publishEntry(activeRegistry: UiAutomationRegistry) {
        val updated = RegisteredUiTarget(
            token = token, targetId = spec.targetId, role = spec.role, label = spec.label,
            dataId = spec.dataId, entryId = spec.entryId, occurrence = spec.occurrence,
            enabled = spec.enabled, checked = spec.checked, selected = spec.selected, value = spec.value,
            interactive = spec.interactive, onClick = spec.onClick, onLongClick = spec.onLongClick,
            onSetSlider = spec.onSetSlider, onInputText = spec.onInputText, initialBoundsPx = lastBoundsPx,
        ).also { it.coordinates = lastCoordinates }
        entry = updated
        activeRegistry.registerTarget(updated)
    }
}
