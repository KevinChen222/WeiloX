package com.amplayer.navidrome.automation.diagnostics

import com.amplayer.navidrome.automation.ui.UiAutomationRegistry
import com.amplayer.navidrome.automation.ui.resolveActiveContextMenu
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSampleSink
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSourceSampler
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSourceDescriptor
import com.amplayer.navidrome.core.liquidglass.diagnostics.LiquidBackdropDiagnosticEntry
import com.amplayer.navidrome.core.liquidglass.diagnostics.LiquidGlassDiagnosticSnapshot
import com.amplayer.navidrome.core.liquidglass.diagnostics.LiquidGlassDiagnosticsBridge
import com.amplayer.navidrome.ui.navigation.AppShellModalOverlay
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
private data class LiquidBackdropEntryDto(
    val backdropId: String,
    val layer0DrawEpoch: Long = 0L,
    val lastBakedDrawEpoch: Long = 0L,
    val isFrozen: Boolean = false,
    val freezeCount: Long = 0L,
    val lastFreezeDurationMs: Long = 0L,
    val blurRadiusPx: Float = 0f,
    val samplingScale: Float = 1f,
    val luminanceTrigger: String? = null,
    val luminanceTone: String? = null,
)

@Serializable
private data class LiquidGlassSnapshotDto(
    val sourceId: String,
    val schemaVersion: Int,
    val unitSummary: String,
    val supportedModes: List<String>,
    val costTier: String,
    val sensitivityLevel: String,
    val active: Boolean,
    val correlationId: String? = null,
    val backdropCount: Int = 0,
    val totalFreezeCount: Long = 0L,
    val activeBackdropId: String? = null,
    val layer0DrawEpoch: Long = 0L,
    val lastBakedDrawEpoch: Long = 0L,
    val isFrozen: Boolean = false,
    val blurRadiusPx: Float = 0f,
    val samplingScale: Float = 1f,
    val luminanceTrigger: String? = null,
    val luminanceTone: String? = null,
    val backdrops: List<LiquidBackdropEntryDto> = emptyList(),
)

internal data class GestureNavSampleSnapshot(
    val predictiveBackEnabled: Boolean,
    val backStackDepth: Int,
    val activeOverlay: String,
    val inTransition: Boolean,
    val route: String? = null,
    val canPopBrowseRoute: Boolean = false,
)

@Serializable
private data class GestureNavSnapshotDto(
    val sourceId: String,
    val schemaVersion: Int,
    val unitSummary: String,
    val supportedModes: List<String>,
    val costTier: String,
    val sensitivityLevel: String,
    val active: Boolean,
    val correlationId: String? = null,
    val predictiveBackEnabled: Boolean = false,
    val backStackDepth: Int = 0,
    val activeOverlay: String = GestureNavDiagnosticSource.OVERLAY_NONE,
    val inTransition: Boolean = false,
    val route: String? = null,
    val canPopBrowseRoute: Boolean = false,
)

@Singleton
class LiquidGlassDiagnosticSource internal constructor(
    private val snapshotProvider: () -> LiquidGlassDiagnosticSnapshot = LiquidGlassDiagnosticsBridge::snapshot,
) : DiagnosticsSource, DiagnosticsFrameSourceSampler {

    @Inject
    constructor() : this(
        snapshotProvider = LiquidGlassDiagnosticsBridge::snapshot,
    )

    private class RegisteredMetricKeys(
        val backdropCount: Int,
        val totalFreezeCount: Int,
        val layer0DrawEpoch: Int,
        val lastBakedDrawEpoch: Int,
        val isFrozen: Int,
        val blurRadiusPx: Int,
        val samplingScale: Int,
    )

    private class ActiveSamplingSession(
        val sink: DiagnosticsFrameSampleSink,
        val keys: RegisteredMetricKeys,
    )

    override val descriptor: DiagnosticsSourceDescriptor = DiagnosticsSourceDescriptor(
        id = SOURCE_ID,
        domain = DOMAIN,
        gateBit = DiagnosticsGate.BIT_GLASS_BACKDROP,
        summary = "Liquid glass Layer-0 draw epochs, shared blur baking, freeze state, and luminance probes " +
            "(units=$UNIT_SUMMARY, modes=${SUPPORTED_MODES.joinToString(",")}, " +
            "cost=$COST_TIER, sensitivity=$SENSITIVITY_LEVEL)",
        redactionPolicy = SENSITIVITY_LEVEL,
        schemaVersion = SCHEMA_VERSION,
    )

    override val samplerId: String = SOURCE_ID

    override val requiredGateBits: Long = DiagnosticsGate.BIT_GLASS_BACKDROP

    private val lock = Any()

    @Volatile
    private var activeSession: ActiveSamplingSession? = null

    override fun start(sink: DiagnosticsFrameSampleSink) {
        val session = ActiveSamplingSession(sink = sink, keys = registerKeys(sink))
        synchronized(lock) {
            activeSession = session
        }
    }

    override fun stop() {
        synchronized(lock) {
            activeSession = null
        }
    }

    override fun sampleNow(
        sink: DiagnosticsFrameSampleSink,
        monoNanos: Long,
        stepIndex: Int,
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_GLASS_BACKDROP)) return
        val session = activeSession?.takeIf { it.sink === sink }
            ?: ActiveSamplingSession(sink = sink, keys = registerKeys(sink))
        val snap = snapshotProvider()
        val primary = selectActiveBackdrop(snap)
        if (!sink.beginFrame(monoNanos = monoNanos, stepIndex = stepIndex)) return
        val k = session.keys
        sink.putMetric(k.backdropCount, snap.backdrops.size.toFloat())
        sink.putMetric(k.totalFreezeCount, snap.totalFreezeCount.toFloat())
        sink.putMetric(k.layer0DrawEpoch, primary?.layer0DrawEpoch?.toFloat() ?: 0f)
        sink.putMetric(k.lastBakedDrawEpoch, primary?.lastBakedDrawEpoch?.toFloat() ?: 0f)
        sink.putMetric(k.isFrozen, if (primary?.isFrozen == true) 1f else 0f)
        sink.putMetric(k.blurRadiusPx, primary?.blurRadiusPx ?: 0f)
        sink.putMetric(k.samplingScale, primary?.samplingScale ?: 1f)
        sink.commitFrame()
    }

    override suspend fun collectSnapshotJson(
        correlationId: String?,
        maxBytes: Int,
    ): String {
        val active = isActive()
        val snap = if (active) snapshotProvider() else null
        val primary = snap?.let(::selectActiveBackdrop)
        val entries = snap?.backdrops?.values?.map { entry ->
            LiquidBackdropEntryDto(
                backdropId = entry.backdropId,
                layer0DrawEpoch = entry.layer0DrawEpoch,
                lastBakedDrawEpoch = entry.lastBakedDrawEpoch,
                isFrozen = entry.isFrozen,
                freezeCount = entry.freezeCount,
                lastFreezeDurationMs = entry.lastFreezeDurationMs,
                blurRadiusPx = entry.blurRadiusPx,
                samplingScale = entry.samplingScale,
                luminanceTrigger = entry.luminanceTrigger,
                luminanceTone = entry.luminanceTone,
            )
        }.orEmpty()
        val dto = LiquidGlassSnapshotDto(
            sourceId = SOURCE_ID,
            schemaVersion = SCHEMA_VERSION,
            unitSummary = UNIT_SUMMARY,
            supportedModes = SUPPORTED_MODES,
            costTier = COST_TIER,
            sensitivityLevel = SENSITIVITY_LEVEL,
            active = active,
            correlationId = correlationId,
            backdropCount = snap?.backdrops?.size ?: 0,
            totalFreezeCount = snap?.totalFreezeCount ?: 0L,
            activeBackdropId = primary?.backdropId,
            layer0DrawEpoch = primary?.layer0DrawEpoch ?: 0L,
            lastBakedDrawEpoch = primary?.lastBakedDrawEpoch ?: 0L,
            isFrozen = primary?.isFrozen ?: false,
            blurRadiusPx = primary?.blurRadiusPx ?: 0f,
            samplingScale = primary?.samplingScale ?: 1f,
            luminanceTrigger = primary?.luminanceTrigger,
            luminanceTone = primary?.luminanceTone,
            backdrops = entries,
        )
        return AutomationJson.encodeToString(dto)
    }

    private fun selectActiveBackdrop(snap: LiquidGlassDiagnosticSnapshot): LiquidBackdropDiagnosticEntry? =
        snap.backdrops.values.maxByOrNull { it.updatedMonoNanos }

    private fun registerKeys(sink: DiagnosticsFrameSampleSink): RegisteredMetricKeys =
        RegisteredMetricKeys(
            backdropCount = sink.registerMetricKey(METRIC_BACKDROP_COUNT),
            totalFreezeCount = sink.registerMetricKey(METRIC_TOTAL_FREEZE_COUNT),
            layer0DrawEpoch = sink.registerMetricKey(METRIC_LAYER0_DRAW_EPOCH),
            lastBakedDrawEpoch = sink.registerMetricKey(METRIC_LAST_BAKED_DRAW_EPOCH),
            isFrozen = sink.registerMetricKey(METRIC_IS_FROZEN),
            blurRadiusPx = sink.registerMetricKey(METRIC_BLUR_RADIUS_PX),
            samplingScale = sink.registerMetricKey(METRIC_SAMPLING_SCALE),
        )

    companion object {
        const val SOURCE_ID: String = "glass.backdrop"
        const val DOMAIN: String = "render"
        const val SCHEMA_VERSION: Int = 1
        const val UNIT_SUMMARY: String = "epoch/px/scale/count"
        val SUPPORTED_MODES: List<String> = listOf("trace", "shots", "video")
        const val COST_TIER: String = "low"
        const val SENSITIVITY_LEVEL: String = "none"

        const val METRIC_BACKDROP_COUNT: String = "glass.backdrop.count"
        const val METRIC_TOTAL_FREEZE_COUNT: String = "glass.backdrop.total_freeze_count"
        const val METRIC_LAYER0_DRAW_EPOCH: String = "glass.backdrop.layer0_draw_epoch"
        const val METRIC_LAST_BAKED_DRAW_EPOCH: String = "glass.backdrop.last_baked_draw_epoch"
        const val METRIC_IS_FROZEN: String = "glass.backdrop.is_frozen"
        const val METRIC_BLUR_RADIUS_PX: String = "glass.backdrop.blur_radius_px"
        const val METRIC_SAMPLING_SCALE: String = "glass.backdrop.sampling_scale"
    }
}

@Singleton
class GestureNavDiagnosticSource internal constructor(
    private val sampleStateProvider: () -> GestureNavSampleSnapshot?,
) : DiagnosticsSource, DiagnosticsFrameSourceSampler {

    @Inject
    constructor(
        registry: UiAutomationRegistry,
    ) : this(
        sampleStateProvider = { readRegistrySnapshot(registry) },
    )

    private class RegisteredMetricKeys(
        val predictiveBackEnabled: Int,
        val backStackDepth: Int,
        val hasActiveOverlay: Int,
        val inTransition: Int,
    )

    private class ActiveSamplingSession(
        val sink: DiagnosticsFrameSampleSink,
        val keys: RegisteredMetricKeys,
    )

    override val descriptor: DiagnosticsSourceDescriptor = DiagnosticsSourceDescriptor(
        id = SOURCE_ID,
        domain = DOMAIN,
        gateBit = DiagnosticsGate.BIT_GESTURE_NAV,
        summary = "Predictive back configuration, browse back-stack depth, overlay ownership, and transition state " +
            "(units=$UNIT_SUMMARY, modes=${SUPPORTED_MODES.joinToString(",")}, " +
            "cost=$COST_TIER, sensitivity=$SENSITIVITY_LEVEL)",
        redactionPolicy = SENSITIVITY_LEVEL,
        schemaVersion = SCHEMA_VERSION,
    )

    override val samplerId: String = SOURCE_ID

    override val requiredGateBits: Long = DiagnosticsGate.BIT_GESTURE_NAV

    private val lock = Any()

    @Volatile
    private var activeSession: ActiveSamplingSession? = null

    override fun start(sink: DiagnosticsFrameSampleSink) {
        val session = ActiveSamplingSession(sink = sink, keys = registerKeys(sink))
        synchronized(lock) {
            activeSession = session
        }
    }

    override fun stop() {
        synchronized(lock) {
            activeSession = null
        }
    }

    override fun sampleNow(
        sink: DiagnosticsFrameSampleSink,
        monoNanos: Long,
        stepIndex: Int,
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_GESTURE_NAV)) return
        val session = activeSession?.takeIf { it.sink === sink }
            ?: ActiveSamplingSession(sink = sink, keys = registerKeys(sink))
        val snap = sampleStateProvider() ?: return
        if (!sink.beginFrame(monoNanos = monoNanos, stepIndex = stepIndex)) return
        val k = session.keys
        sink.putMetric(k.predictiveBackEnabled, if (snap.predictiveBackEnabled) 1f else 0f)
        sink.putMetric(k.backStackDepth, snap.backStackDepth.toFloat())
        sink.putMetric(k.hasActiveOverlay, if (snap.activeOverlay != OVERLAY_NONE) 1f else 0f)
        sink.putMetric(k.inTransition, if (snap.inTransition) 1f else 0f)
        sink.commitFrame()
    }

    override suspend fun collectSnapshotJson(
        correlationId: String?,
        maxBytes: Int,
    ): String {
        val active = isActive()
        val snap = if (active) sampleStateProvider() else null
        val dto = GestureNavSnapshotDto(
            sourceId = SOURCE_ID,
            schemaVersion = SCHEMA_VERSION,
            unitSummary = UNIT_SUMMARY,
            supportedModes = SUPPORTED_MODES,
            costTier = COST_TIER,
            sensitivityLevel = SENSITIVITY_LEVEL,
            active = active,
            correlationId = correlationId,
            predictiveBackEnabled = snap?.predictiveBackEnabled ?: false,
            backStackDepth = snap?.backStackDepth ?: 0,
            activeOverlay = snap?.activeOverlay ?: OVERLAY_NONE,
            inTransition = snap?.inTransition ?: false,
            route = snap?.route,
            canPopBrowseRoute = snap?.canPopBrowseRoute ?: false,
        )
        return AutomationJson.encodeToString(dto)
    }

    private fun registerKeys(sink: DiagnosticsFrameSampleSink): RegisteredMetricKeys =
        RegisteredMetricKeys(
            predictiveBackEnabled = sink.registerMetricKey(METRIC_PREDICTIVE_BACK_ENABLED),
            backStackDepth = sink.registerMetricKey(METRIC_BACK_STACK_DEPTH),
            hasActiveOverlay = sink.registerMetricKey(METRIC_HAS_ACTIVE_OVERLAY),
            inTransition = sink.registerMetricKey(METRIC_IN_TRANSITION),
        )

    companion object {
        const val SOURCE_ID: String = "gesture.nav"
        const val DOMAIN: String = "navigation"
        const val SCHEMA_VERSION: Int = 1
        const val UNIT_SUMMARY: String = "depth/flag"
        val SUPPORTED_MODES: List<String> = listOf("trace", "shots", "video")
        const val COST_TIER: String = "low"
        const val SENSITIVITY_LEVEL: String = "none"

        const val OVERLAY_NONE: String = "none"
        const val OVERLAY_CONTEXT_MENU: String = "context_menu"
        const val OVERLAY_PLAYER_SHEET: String = "player_sheet"

        const val METRIC_PREDICTIVE_BACK_ENABLED: String = "gesture.nav.predictive_back_enabled"
        const val METRIC_BACK_STACK_DEPTH: String = "gesture.nav.back_stack_depth"
        const val METRIC_HAS_ACTIVE_OVERLAY: String = "gesture.nav.has_active_overlay"
        const val METRIC_IN_TRANSITION: String = "gesture.nav.in_transition"

        private fun readRegistrySnapshot(registry: UiAutomationRegistry): GestureNavSampleSnapshot? {
            val bindings = registry.bindings ?: return null
            val navState = bindings.navState
            val activeOverlay = when {
                resolveActiveContextMenu(bindings) != null -> OVERLAY_CONTEXT_MENU
                bindings.playerSheetState.isExpanded -> OVERLAY_PLAYER_SHEET
                navState.modalOverlay != AppShellModalOverlay.NONE ->
                    navState.modalOverlay.name.lowercase(Locale.ROOT)
                else -> OVERLAY_NONE
            }
            val inTransition = !bindings.isModalSettledProvider() ||
                bindings.albumZoomController?.isActive == true ||
                bindings.mochiCardExpandRegistry?.isFlightActive == true ||
                bindings.mochiCardExpandRegistry?.isActivePredictiveBack == true ||
                navState.modalOverlay != navState.renderedModalOverlay
            return GestureNavSampleSnapshot(
                predictiveBackEnabled = bindings.uiSettingsViewModel.predictiveBackEnabled.value,
                backStackDepth = navState.backStack.size,
                activeOverlay = activeOverlay,
                inTransition = inTransition,
                route = registry.currentRouteOrNull(),
                canPopBrowseRoute = navState.canPopBrowseRoute,
            )
        }
    }
}
