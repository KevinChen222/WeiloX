package com.amplayer.navidrome.core.automation.registry

import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.navigation.UiPlanResponse
import com.amplayer.navidrome.core.automation.navigation.UiTargetDescriptor
import com.amplayer.navidrome.core.automation.navigation.UiTargetDetailResponse
import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.navigation.UiTargetsResponse
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.protocol.CapabilitiesResponse
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.automation.spi.UiChildrenPage
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import com.amplayer.navidrome.core.automation.transport.DebugNavigationRouteHandler
import com.amplayer.navidrome.core.automation.transport.DebugProviderDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationRegistriesTest {

    private class FakeClock(var nowMs: Long = 10_000L) : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = nowMs
    }

    private fun equalizerTargetContributor(): TargetCatalogContributor = object : TargetCatalogContributor {
        override val contributorId: String = "settings.equalizer"
        override fun targets(): List<UiTargetDescriptor> = listOf(
            UiTargetDescriptor(
                id = "settings.playback",
                category = "settings",
                description = "Playback settings subpage",
                supportedActions = listOf("open", "scroll"),
                type = AutomationTargetType.PAGE.wireName,
            ),
            UiTargetDescriptor(
                id = "settings.playback.equalizer",
                category = "settings",
                description = "Parametric equalizer settings page",
                supportedActions = listOf("open", "scroll"),
                type = AutomationTargetType.PAGE.wireName,
            ),
            UiTargetDescriptor(
                id = "settings.equalizer.band",
                category = "settings",
                description = "Equalizer gain slider for a frequency band",
                params = listOf(
                    UiTargetParamSpec(
                        name = "gainDb",
                        type = "float",
                        required = true,
                        description = "Band gain in decibels",
                        min = -12.0,
                        max = 12.0,
                    ),
                ),
                supportedActions = AutomationTargetType.SLIDER.defaultActions,
                type = AutomationTargetType.SLIDER.wireName,
            ),
        )
    }

    private fun equalizerNavigationContributor(): NavigationNodeContributor = object : NavigationNodeContributor {
        override val contributorId: String = "settings.equalizer.nav"
        override fun edges(): List<NavigationNodeEdge> = listOf(
            NavigationNodeEdge(
                nodeId = "settings.playback",
                parentId = "settings",
                entryAction = "open_settings_subpage",
                entryParams = mapOf("subPage" to "playback"),
            ),
            NavigationNodeEdge(
                nodeId = "settings.playback.equalizer",
                parentId = "settings.playback",
                entryAction = "open_subpage",
                entryParams = mapOf("subPage" to "equalizer"),
            ),
            NavigationNodeEdge(
                nodeId = "settings.equalizer.band",
                parentId = "settings.playback.equalizer",
                entryAction = "scroll_to_target",
                requiredParams = listOf("bandIndex"),
            ),
        )
    }

    private fun lyricsScrubAdapter(): AutomationActionAdapter = object : AutomationActionAdapter {
        override val adapterId: String = "player.lyrics_scrub"
        override val descriptor: AutomationActionAdapterDescriptor = AutomationActionAdapterDescriptor(
            action = "lyrics_scrub",
            description = "Seek playback by scrubbing a synchronized lyrics line",
            targetTypes = listOf(AutomationTargetType.LIST.wireName, AutomationTargetType.CUSTOM.wireName),
            params = listOf(UiTargetParamSpec(name = "lineIndex", type = "int", required = true, min = 0.0)),
        )

        override suspend fun execute(
            targetId: String,
            action: String,
            params: Map<String, String>,
        ): UiActionExecutionOutcome = UiActionExecutionOutcome(ok = true, actionExecuted = true)
    }

    private fun equalizerPresetTool(): AutomationToolContributor = object : AutomationToolContributor {
        override val descriptor: AutomationToolDescriptor = AutomationToolDescriptor(
            id = "audio.apply_eq_preset",
            description = "Apply a named parametric equalizer preset",
            parametersSchema = listOf(
                UiTargetParamSpec(name = "preset", type = "string", required = true, allowedValues = listOf("flat", "bass_boost")),
                UiTargetParamSpec(name = "preampDb", type = "float", required = false, min = -12.0, max = 12.0),
            ),
            returnSchema = "eq_preset_result_v1",
            requiredScopes = listOf(AdbAutomationScope.UI_ACT.wireName),
            sideEffectLevel = ToolSideEffectLevel.LOCAL_STATE.wireName,
            sourcePluginId = null,
        )

        override suspend fun invoke(request: AutomationToolRequest): AutomationToolResult =
            AutomationToolResult(
                ok = true,
                payloadJson = """{"ok":true,"preset":"${request.arguments["preset"]}"}""",
                mutationCommitted = true,
            )
    }

    @Test
    fun `contributed page and slider work automatically across targets actions and planner from home and player lyrics`() = runTest {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.UI_READ_NAV))
        val guard = AutomationLifecycleGuard(sessionManager, clock)
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)

        val targetRegistry = TargetRegistry.createForTesting(setOf(equalizerTargetContributor()))
        val navRegistry = NavigationRegistry.createForTesting(setOf(equalizerNavigationContributor()))
        val actionRegistry = ActionRegistry.createForTesting(setOf(lyricsScrubAdapter()))
        val toolRegistry = ToolRegistry.createForTesting(setOf(equalizerPresetTool()))

        var liveSnapshot = UiHostSnapshot(revision = 5L, currentPage = "home", currentTab = "home")
        val bridge = object : UiAutomationHostBridge {
            override fun currentSnapshot(): UiHostSnapshot = liveSnapshot
            override fun listVisibleElements() = emptyList<com.amplayer.navidrome.core.automation.navigation.UiVisibleElement>()
            override suspend fun listChildren(parentId: String, params: Map<String, String>) = UiChildrenPage()
            override suspend fun executeStep(step: com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec) =
                UiStepExecutionOutcome(ok = true, newPage = step.to)
            override suspend fun waitForSettled(timeoutMs: Long): Boolean = true
            override suspend fun inspectTarget(targetId: String, params: Map<String, String>) =
                UiTargetInspection(found = true, visible = true, enabled = true, settled = true)
            override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>) =
                UiActionExecutionOutcome(ok = true, actionExecuted = true)
        }
        val engine = UiAutomationEngine.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            hostBridge = bridge,
            clock = clock,
            targetRegistry = targetRegistry,
            navigationRegistry = navRegistry,
        )
        val navHandler = DebugNavigationRouteHandler(sessionManager, engine, actionRegistry, toolRegistry)
        val dispatcher = DebugProviderDispatcher.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            navigationRouteHandler = navHandler,
        )

        // Capabilities advertises all 5 discovery endpoints.
        val caps = AutomationJson.decodeFromString<CapabilitiesResponse>(dispatcher.dispatchReadUri("/v1/capabilities").json)
        assertTrue("/v1/capabilities" in caps.supportedEndpoints)
        assertTrue("/v1/targets" in caps.supportedEndpoints)
        assertTrue("/v1/actions" in caps.supportedEndpoints)
        assertTrue("/v1/tools" in caps.supportedEndpoints)
        assertTrue("/v1/diagnostics/sources" in caps.supportedEndpoints)

        // /v1/targets discovers newly contributed equalizer page and slider without core catalog edits.
        val targetsRes = dispatcher.dispatchReadUri("/v1/targets", mapOf("q" to "equalizer"))
        assertTrue(targetsRes.ok)
        val targetsDto = AutomationJson.decodeFromString<UiTargetsResponse>(targetsRes.json)
        assertEquals(2, targetsDto.totalCount)
        assertTrue(targetsDto.targets.any { it.id == "settings.playback.equalizer" })
        assertTrue(targetsDto.targets.any { it.id == "settings.equalizer.band" })

        // /v1/targets/settings.equalizer.band exposes self-describing slider type and min/max schema.
        val detailRes = dispatcher.dispatchReadUri("/v1/targets/settings.equalizer.band")
        assertTrue(detailRes.ok)
        val band = AutomationJson.decodeFromString<UiTargetDetailResponse>(detailRes.json).target
        assertEquals(AutomationTargetType.SLIDER.wireName, band.type)
        assertEquals(-12.0, requireNotNull(band.params.single().min), 1e-6)
        assertEquals(12.0, requireNotNull(band.params.single().max), 1e-6)

        // /v1/actions exposes built-in archetype defaults + custom adapters.
        val actionsRes = dispatcher.dispatchReadUri("/v1/actions")
        assertTrue(actionsRes.ok)
        val actionsDto = AutomationJson.decodeFromString<ActionsCatalogResponse>(actionsRes.json)
        assertEquals(listOf("click", "long_click"), actionsDto.targetTypeDefaults["button"])
        assertEquals(listOf("read", "enable", "disable", "toggle"), actionsDto.targetTypeDefaults["switch"])
        assertEquals(listOf("read", "set"), actionsDto.targetTypeDefaults["slider"])
        assertEquals(1, actionsDto.customAdapters.size)
        assertEquals("lyrics_scrub", actionsDto.customAdapters.single().action)

        // plan("settings.playback.equalizer") from home plans settings -> playback -> equalizer automatically.
        val planFromHome = AutomationJson.decodeFromString<UiPlanResponse>(
            dispatcher.dispatchCall("plan", "settings.playback.equalizer").json,
        )
        assertTrue(planFromHome.ok)
        assertTrue(planFromHome.reachable)
        assertEquals(
            listOf(
                UiNavigationPlanner.STEP_OPEN_SETTINGS,
                "open_settings_subpage",
                "open_subpage",
            ),
            planFromHome.steps.map { it.action },
        )
        assertEquals("settings.playback.equalizer", planFromHome.steps.last().to)

        // plan("settings.playback.equalizer") from player.lyrics closes lyrics, collapses player, then opens chain.
        liveSnapshot = UiHostSnapshot(
            revision = 6L,
            currentPage = "player.lyrics",
            currentTab = "home",
            isPlayerExpanded = true,
            isLyricsOpen = true,
        )
        val planFromLyrics = AutomationJson.decodeFromString<UiPlanResponse>(
            dispatcher.dispatchCall("plan", "settings.playback.equalizer").json,
        )
        assertTrue(planFromLyrics.ok)
        assertEquals(
            listOf(
                UiNavigationPlanner.STEP_CLOSE_LYRICS,
                UiNavigationPlanner.STEP_COLLAPSE_PLAYER,
                UiNavigationPlanner.STEP_OPEN_SETTINGS,
                "open_settings_subpage",
                "open_subpage",
            ),
            planFromLyrics.steps.map { it.action },
        )

        // Already on settings.playback.equalizer reuses parent cleanly for settings.equalizer.band.
        liveSnapshot = UiHostSnapshot(
            revision = 7L,
            currentPage = "settings.playback.equalizer",
            isSettingsOpen = true,
        )
        val planBand = AutomationJson.decodeFromString<UiPlanResponse>(
            dispatcher.dispatchCall("plan", "settings.equalizer.band", mapOf("bandIndex" to "2")).json,
        )
        assertTrue(planBand.ok)
        assertEquals(listOf("scroll_to_target"), planBand.steps.map { it.action })
        assertEquals("2", planBand.steps.single().params["bandIndex"])
    }

    @Test
    fun `tool registry exposes schema over v1 tools enforces scopes self elevation and plugin cleanup`() = runTest {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        // Diagnostics-only session can still read /v1/tools (any active scope).
        sessionManager.startSession(setOf(AdbAutomationScope.DIAGNOSTICS))
        val guard = AutomationLifecycleGuard(sessionManager, clock)
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        val toolRegistry = ToolRegistry.createForTesting(setOf(equalizerPresetTool()))
        val engine = UiAutomationEngine.createForTesting(sessionManager, guard, registry, null, clock)
        val navHandler = DebugNavigationRouteHandler(sessionManager, engine, ActionRegistry.Empty, toolRegistry)
        val dispatcher = DebugProviderDispatcher.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            navigationRouteHandler = navHandler,
        )

        val pluginTool = object : AutomationToolContributor {
            override val descriptor = AutomationToolDescriptor(
                id = "plugin.demo.refresh_feed",
                description = "Refresh demo plugin feed",
                requiredScopes = listOf(AdbAutomationScope.UI_READ_NAV.wireName),
                sideEffectLevel = ToolSideEffectLevel.READ_ONLY.wireName,
                sourcePluginId = "com.example.demo",
            )
            override suspend fun invoke(request: AutomationToolRequest) =
                AutomationToolResult(ok = true, payloadJson = """{"ok":true}""")
        }
        assertTrue(toolRegistry.registerDynamicTool(pluginTool))

        // Self-elevation dynamic tool registration is rejected.
        val forbiddenTool = object : AutomationToolContributor {
            override val descriptor = AutomationToolDescriptor(id = "grant_scope_admin", description = "Forbidden")
            override suspend fun invoke(request: AutomationToolRequest) = AutomationToolResult(ok = true, payloadJson = "{}")
        }
        assertFalse(toolRegistry.registerDynamicTool(forbiddenTool))

        val toolsRes = dispatcher.dispatchReadUri("/v1/tools")
        assertTrue(toolsRes.ok)
        val toolsDto = AutomationJson.decodeFromString<ToolsCatalogResponse>(toolsRes.json)
        assertEquals(2, toolsDto.totalCount)
        val eqTool = toolsDto.tools.first { it.id == "audio.apply_eq_preset" }
        assertEquals(ToolSideEffectLevel.LOCAL_STATE.wireName, eqTool.sideEffectLevel)
        assertEquals(listOf(AdbAutomationScope.UI_ACT.wireName), eqTool.requiredScopes)
        assertEquals(-12.0, requireNotNull(eqTool.parametersSchema.first { it.name == "preampDb" }.min), 1e-6)
        assertEquals(12.0, requireNotNull(eqTool.parametersSchema.first { it.name == "preampDb" }.max), 1e-6)
        assertEquals("com.example.demo", toolsDto.tools.first { it.id == "plugin.demo.refresh_feed" }.sourcePluginId)

        // Invocation enforces required scopes.
        val denied = toolRegistry.invokeTool(
            AutomationToolRequest("req-1", "audio.apply_eq_preset", mapOf("preset" to "flat")),
            grantedScopes = setOf(AdbAutomationScope.UI_READ_NAV),
        )
        assertFalse(denied.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, denied.errorCode)

        val allowed = toolRegistry.invokeTool(
            AutomationToolRequest("req-2", "audio.apply_eq_preset", mapOf("preset" to "flat")),
            grantedScopes = setOf(AdbAutomationScope.UI_ACT),
        )
        assertTrue(allowed.ok)
        assertTrue(allowed.mutationCommitted)

        // Unregistering plugin removes only that plugin's dynamic tools.
        assertEquals(1, toolRegistry.unregisterPluginTools("com.example.demo"))
        assertEquals(1, toolRegistry.listTools().size)
    }
}
