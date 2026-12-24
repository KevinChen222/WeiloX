package com.amplayer.navidrome.automation

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.automation.diagnostics.ArtworkCoverDiagnosticSource
import com.amplayer.navidrome.automation.diagnostics.ArtworkFluidDiagnosticSource
import com.amplayer.navidrome.automation.diagnostics.FrameTimingDiagnosticSource
import com.amplayer.navidrome.automation.diagnostics.GestureNavDiagnosticSource
import com.amplayer.navidrome.automation.diagnostics.LiquidGlassDiagnosticSource
import com.amplayer.navidrome.automation.diagnostics.NavFrameScheduler
import com.amplayer.navidrome.automation.diagnostics.NavTransitionDiagnosticSource
import com.amplayer.navidrome.automation.diagnostics.PlaybackCoreDiagnosticSource
import com.amplayer.navidrome.automation.diagnostics.PluginRuntimeDiagnosticSource
import com.amplayer.navidrome.automation.diagnostics.RuntimePerfDiagnosticSource
import com.amplayer.navidrome.automation.diagnostics.RuntimePerfProbe
import com.amplayer.navidrome.automation.diagnostics.RuntimePerfRawSample
import com.amplayer.navidrome.automation.ui.AppUiAutomationHostBridge
import com.amplayer.navidrome.automation.ui.AppUiAutomationStepExecutor
import com.amplayer.navidrome.automation.ui.RegisteredUiTarget
import com.amplayer.navidrome.automation.ui.UiAutomationRegistry
import com.amplayer.navidrome.core.automation.agent.AgentMutationLedgerStore
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistToolContributors
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistToolNames
import com.amplayer.navidrome.core.automation.agent.AgentPluginToolDispatcher
import com.amplayer.navidrome.core.automation.agent.SourcePayloadSessionCache
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiTargetDescriptor
import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.automation.registry.DiagnosticRegistry
import com.amplayer.navidrome.core.automation.registry.NavigationRegistry
import com.amplayer.navidrome.core.automation.registry.NavigationStepHandler
import com.amplayer.navidrome.core.automation.registry.TargetCatalogContributor
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.automation.registry.ToolRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.spi.DefaultAutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.source.NoOpPluginRateLimitInspector
import com.amplayer.navidrome.ui.library.LibraryAutomationContributor
import com.amplayer.navidrome.ui.player.PlayerAutomationContributor
import com.amplayer.navidrome.ui.plugin.PluginAutomationContributor
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppExtensibilityWiringTest {

    private fun fakePlaybackController(): PlaybackController {
        val state = MutableStateFlow(PlaybackUiState())
        return Proxy.newProxyInstance(
            PlaybackController::class.java.classLoader,
            arrayOf(PlaybackController::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getPlaybackState" -> state
                "getPodcastResumeCheckpoints" -> emptyFlow<Any>()
                else -> null
            }
        } as PlaybackController
    }

    @Test
    fun `AppUiAutomationStepExecutor delegates to pluggable NavigationStepHandler before built-in branches`() = runTest {
        val uiRegistry = UiAutomationRegistry()
        var customHandledSteps = 0
        val handler = object : NavigationStepHandler {
            override val handlerId: String = "equalizer.open"
            override fun supports(step: UiNavStepSpec): Boolean = step.action == "open_equalizer"
            override suspend fun execute(step: UiNavStepSpec): UiStepExecutionOutcome {
                customHandledSteps += 1
                return UiStepExecutionOutcome(ok = true, newPage = "settings.playback.equalizer")
            }
        }
        val executor = AppUiAutomationStepExecutor(
            registry = uiRegistry,
            playbackController = fakePlaybackController(),
            stepHandlers = setOf(handler),
            uiDispatcher = Dispatchers.Unconfined,
        )

        val customRes = executor.executeStep(
            UiNavStepSpec(step = 1, action = "open_equalizer", from = "settings", to = "settings.playback.equalizer"),
        )
        assertTrue(customRes.ok)
        assertEquals("settings.playback.equalizer", customRes.newPage)
        assertEquals(1, customHandledSteps)

        val fallbackRes = executor.executeStep(
            UiNavStepSpec(step = 2, action = "open_settings", from = "home", to = "settings"),
        )
        assertFalse(fallbackRes.ok)
        assertEquals(UiNavErrorCodes.BRIDGE_UNAVAILABLE, fallbackRes.errorCode)
    }

    @Test
    fun `AppUiAutomationHostBridge executeAction handles read enable disable toggle set clear and bounds validation`() = runTest {
        val uiRegistry = UiAutomationRegistry()
        val sliderContributor = object : TargetCatalogContributor {
            override val contributorId: String = "test.slider"
            override fun targets(): List<UiTargetDescriptor> = listOf(
                UiTargetDescriptor(
                    id = "settings.eq.band",
                    category = "settings",
                    description = "EQ Band Slider",
                    params = listOf(UiTargetParamSpec(name = "gain", type = "number", min = -12.0, max = 12.0)),
                    supportedActions = AutomationTargetType.SLIDER.defaultActions,
                    type = AutomationTargetType.SLIDER.wireName,
                ),
            )
        }
        val targetRegistry = TargetRegistry.createForTesting(setOf(sliderContributor))
        val bridge = AppUiAutomationHostBridge(
            registry = uiRegistry,
            playbackController = fakePlaybackController(),
            targetRegistry = targetRegistry,
            stepHandlers = emptySet(),
            uiDispatcher = Dispatchers.Unconfined,
        )

        // 1. Switch: read (no mutation), idempotent enable/disable, toggle
        var switchChecked = false
        var switchClicks = 0
        val switchToken = uiRegistry.nextToken()
        fun publishSwitch(enabled: Boolean = true) {
            uiRegistry.registerTarget(
                RegisteredUiTarget(
                    token = switchToken,
                    targetId = "settings.eq.enabled",
                    role = AutomationTargetType.SWITCH.wireName,
                    label = "Equalizer",
                    dataId = null,
                    entryId = null,
                    occurrence = null,
                    enabled = enabled,
                    checked = switchChecked,
                    selected = false,
                    value = if (switchChecked) "on" else "off",
                    interactive = true,
                    onClick = {
                        switchClicks += 1
                        switchChecked = !switchChecked
                        publishSwitch(enabled)
                    },
                    onLongClick = null,
                    onSetSlider = null,
                    onInputText = null,
                    initialBoundsPx = Rect(10f, 20f, 110f, 60f),
                ),
            )
        }
        publishSwitch()

        val readInitial = bridge.executeAction("settings.eq.enabled", "read")
        assertTrue(readInitial.ok)
        assertFalse(readInitial.mutationCommitted)
        assertEquals(false, readInitial.checked)
        assertEquals("off", readInitial.value)
        assertNotNull(readInitial.boundsDp)
        assertEquals(0, switchClicks)

        // Disable when already false -> idempotent no-op (0 clicks)
        val disableNoOp = bridge.executeAction("settings.eq.enabled", "disable")
        assertTrue(disableNoOp.ok)
        assertFalse(disableNoOp.actionExecuted)
        assertFalse(disableNoOp.mutationCommitted)
        assertEquals(false, disableNoOp.checked)
        assertEquals(0, switchClicks)

        // Enable when false -> 1 click, checked becomes true
        val enableMutate = bridge.executeAction("settings.eq.enabled", "enable")
        assertTrue(enableMutate.ok)
        assertTrue(enableMutate.actionExecuted)
        assertTrue(enableMutate.mutationCommitted)
        assertEquals(true, enableMutate.checked)
        assertEquals(1, switchClicks)

        // Enable when already true -> idempotent no-op (still 1 click)
        val enableNoOp = bridge.executeAction("settings.eq.enabled", "enable")
        assertTrue(enableNoOp.ok)
        assertFalse(enableNoOp.actionExecuted)
        assertFalse(enableNoOp.mutationCommitted)
        assertEquals(true, enableNoOp.checked)
        assertEquals(1, switchClicks)

        // Toggle -> always clicks, flips to false
        val toggleRes = bridge.executeAction("settings.eq.enabled", "toggle")
        assertTrue(toggleRes.ok)
        assertTrue(toggleRes.actionExecuted)
        assertEquals(false, toggleRes.checked)
        assertEquals(2, switchClicks)

        // Read works even when target is disabled without mutating
        publishSwitch(enabled = false)
        val readDisabled = bridge.executeAction("settings.eq.enabled", "read")
        assertTrue(readDisabled.ok)
        assertEquals(false, readDisabled.enabled)
        assertEquals(false, readDisabled.checked)
        assertFalse(readDisabled.mutationCommitted)
        assertEquals(2, switchClicks)

        // 2. Slider: set + min/max validation
        var sliderVal = 0f
        var sliderCalls = 0
        val sliderToken = uiRegistry.nextToken()
        fun publishSlider() {
            uiRegistry.registerTarget(
                RegisteredUiTarget(
                    token = sliderToken,
                    targetId = "settings.eq.band",
                    role = AutomationTargetType.SLIDER.wireName,
                    label = "1kHz Band",
                    dataId = null,
                    entryId = null,
                    occurrence = null,
                    enabled = true,
                    checked = null,
                    selected = null,
                    value = sliderVal.toString(),
                    interactive = true,
                    onClick = null,
                    onLongClick = null,
                    onSetSlider = { v ->
                        sliderCalls += 1
                        sliderVal = v
                        publishSlider()
                    },
                    onInputText = null,
                    initialBoundsPx = Rect(0f, 0f, 200f, 40f),
                ),
            )
        }
        publishSlider()

        val outOfRange = bridge.executeAction("settings.eq.band", "set", mapOf("gain" to "18.0"))
        assertFalse(outOfRange.ok)
        assertEquals(UiNavErrorCodes.INVALID_ARGUMENT, outOfRange.errorCode)
        assertEquals(0, sliderCalls)

        val validSet = bridge.executeAction("settings.eq.band", "set", mapOf("gain" to "-6.5"))
        assertTrue(validSet.ok)
        assertTrue(validSet.actionExecuted)
        assertEquals("-6.5", validSet.value)
        assertEquals(-6.5f, sliderVal, 1e-4f)
        assertEquals(1, sliderCalls)

        // 3. Text field: input_text + clear + read
        var fieldText = ""
        val textToken = uiRegistry.nextToken()
        fun publishText() {
            uiRegistry.registerTarget(
                RegisteredUiTarget(
                    token = textToken,
                    targetId = "settings.eq.preset_name",
                    role = AutomationTargetType.TEXT_FIELD.wireName,
                    label = "Preset Name",
                    dataId = null,
                    entryId = null,
                    occurrence = null,
                    enabled = true,
                    checked = null,
                    selected = null,
                    value = fieldText,
                    interactive = true,
                    onClick = null,
                    onLongClick = null,
                    onSetSlider = null,
                    onInputText = { t ->
                        fieldText = t
                        publishText()
                    },
                    initialBoundsPx = Rect(0f, 0f, 200f, 48f),
                ),
            )
        }
        publishText()

        val inputRes = bridge.executeAction("settings.eq.preset_name", "input_text", mapOf("text" to "Jazz"))
        assertTrue(inputRes.ok)
        assertEquals("Jazz", fieldText)
        assertEquals("Jazz", inputRes.value)

        val clearRes = bridge.executeAction("settings.eq.preset_name", "clear")
        assertTrue(clearRes.ok)
        assertEquals("", fieldText)
        assertEquals("", clearRes.value)
    }

    @Test
    fun `all 4 domain contributors 9 diagnostic sources and 6 playlist tools wire cleanly`() {
        val settings = SettingsAutomationContributor()
        val player = PlayerAutomationContributor()
        val library = LibraryAutomationContributor()
        val plugin = PluginAutomationContributor()

        val targetRegistry = TargetRegistry.createForTesting(setOf(settings, player, library, plugin))
        val navRegistry = NavigationRegistry.createForTesting(setOf(settings, player, library, plugin))
        assertTrue(targetRegistry.isKnownTarget("settings.gestures.predictive_back"))
        assertTrue(targetRegistry.isKnownTarget("settings.personalization.artist_page_style"))
        assertTrue(targetRegistry.isKnownTarget("player.lyrics.share"))
        assertTrue(targetRegistry.isKnownTarget("library.playlist.track.more.cache"))
        assertTrue(targetRegistry.isKnownTarget("library.artist.detail.back"))
        assertTrue(targetRegistry.isKnownTarget("library.artist.detail.play"))
        assertTrue(targetRegistry.isKnownTarget("library.artist.detail.favorite"))
        assertTrue(targetRegistry.isKnownTarget("library.artist.detail.more"))
        assertTrue(targetRegistry.isKnownTarget("library.artist.detail.share"))
        assertTrue(targetRegistry.isKnownTarget("library.artist.detail.info"))
        assertTrue(targetRegistry.isKnownTarget("library.artist.detail.latest_release"))
        assertTrue(targetRegistry.isKnownTarget("library.artist.detail.top_songs"))
        assertTrue(targetRegistry.isKnownTarget("library.artist.detail.bio"))
        assertTrue(targetRegistry.isKnownTarget("library.artist.detail.section_all"))
        assertTrue(targetRegistry.isKnownTarget("plugin.library.section"))
        assertTrue(navRegistry.hasEdge("settings.personalization"))
        assertTrue(navRegistry.hasEdge("player.lyrics.share"))
        assertTrue(navRegistry.hasEdge("library.playlists"))
        assertTrue(navRegistry.hasEdge("servers.plugin.detail"))

        val noOpScheduler = object : NavFrameScheduler {
            override fun start(onFrame: (Long) -> Unit) = Unit
            override fun stop() = Unit
        }
        val sources = setOf(
            NavTransitionDiagnosticSource(sampleStateProvider = { null }, frameScheduler = noOpScheduler),
            FrameTimingDiagnosticSource(activityProvider = { null }),
            ArtworkCoverDiagnosticSource(),
            ArtworkFluidDiagnosticSource(),
            LiquidGlassDiagnosticSource(),
            GestureNavDiagnosticSource(sampleStateProvider = { null }),
            PlaybackCoreDiagnosticSource(playbackStateProvider = { PlaybackUiState() }),
            PluginRuntimeDiagnosticSource(pluginManager = null, rateLimitInspector = NoOpPluginRateLimitInspector),
            RuntimePerfDiagnosticSource(probe = RuntimePerfProbe { RuntimePerfRawSample(100, 20, 30, 10, 0L, 0L, 0L) }),
        )
        val diagRegistry = DiagnosticRegistry(DefaultAutomationDiagnosticsCatalog(sources))
        assertEquals(9, diagRegistry.listSources().size)
        assertEquals(9, diagRegistry.listSources().map { it.descriptor.gateBit }.toSet().size)
        assertTrue(diagRegistry.listSources().all { it.descriptor.gateBit != DiagnosticsGate.BIT_NONE })

        val tempDir = Files.createTempDirectory("app-wiring-tools").toFile()
        try {
            val clock = MonotonicClock { 1_000L }
            val sm = AdbAutomationSessionManager(clock)
            val guard = AutomationLifecycleGuard(sm, clock)
            val dispatcher = AgentPluginToolDispatcher.createForTesting(
                sessionManager = sm,
                lifecycleGuard = guard,
                payloadCache = SourcePayloadSessionCache(sm),
                ledgerStore = AgentMutationLedgerStore(File(tempDir, AgentMutationLedgerStore.FILE_NAME)),
            )
            val toolRegistry = ToolRegistry.createForTesting(AgentPlaylistToolContributors.createAll(dispatcher))
            assertEquals(6, toolRegistry.listTools().size)
            assertEquals(AgentPlaylistToolNames.ALL, toolRegistry.listTools().map { it.id }.toSet())
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
