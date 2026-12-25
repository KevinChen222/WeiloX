package com.amplayer.navidrome.core.automation

import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiTargetCatalogSpec
import com.amplayer.navidrome.core.automation.navigation.UiTargetDescriptor
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.registry.ActionRegistry
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.automation.registry.NavigationRegistry
import com.amplayer.navidrome.core.automation.registry.TargetCatalogContributor
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.session.SelfElevationGuard
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.automation.spi.UiChildrenPage
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiVisibleElement
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationIssue57CoreTest {

    @Test
    fun `SelfElevationGuard blocks mutation of backup credential export switches while allowing read`() {
        val sensitiveTargets = listOf(
            "settings.backup.export.section_servers",
            "settings.backup.export.include_self_hosted_credentials",
        )
        for (target in sensitiveTargets) {
            assertTrue("Read must stay allowed for $target", SelfElevationGuard.checkReadTarget(target).allowed)
            for (action in listOf(UiNavActions.CLICK, "enable", "toggle", "disable")) {
                val res = SelfElevationGuard.checkAction(action = action, target = target)
                assertFalse("Mutation '$action' on '$target' must be denied", res.allowed)
                assertEquals(SelfElevationGuard.ERROR_CODE_SELF_ELEVATION_FORBIDDEN, res.errorCode)
            }
        }
    }

    @Test
    fun `UiAutomationEngine act rejects protected backup credential switches even with UI_ACT scope`() = runTest {
        val clock = MonotonicClock { 1_000L }
        val sm = AdbAutomationSessionManager(clock)
        sm.startSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.UI_ACT))
        val guard = AutomationLifecycleGuard(sm, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
        }
        val reqReg = AutomationRequestRegistry.createForTesting(clock, sm)
        var actionInvocations = 0
        val bridge = object : UiAutomationHostBridge {
            override fun currentSnapshot(): UiHostSnapshot = UiHostSnapshot(currentPage = "settings.backup", settled = true)
            override fun listVisibleElements(): List<UiVisibleElement> = emptyList()
            override suspend fun listChildren(parentId: String, params: Map<String, String>): UiChildrenPage = UiChildrenPage()
            override suspend fun executeStep(step: UiNavStepSpec): UiStepExecutionOutcome = UiStepExecutionOutcome(ok = true)
            override suspend fun waitForSettled(timeoutMs: Long): Boolean = true
            override suspend fun inspectTarget(targetId: String, params: Map<String, String>): UiTargetInspection =
                UiTargetInspection(found = true, visible = true, enabled = true, settled = true)
            override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>): UiActionExecutionOutcome {
                actionInvocations++
                return UiActionExecutionOutcome(ok = true, actionExecuted = true, mutationCommitted = true)
            }
        }
        val contributor = object : TargetCatalogContributor {
            override val contributorId: String = "test_backup"
            override fun targets(): List<UiTargetDescriptor> = listOf(
                UiTargetDescriptor(
                    id = "settings.backup.export.section_servers",
                    category = "settings",
                    description = "Servers",
                    supportedActions = listOf("read", "click", "toggle", "enable", "disable"),
                    protectedFromMutation = true,
                    type = AutomationTargetType.SWITCH.wireName,
                ),
                UiTargetDescriptor(
                    id = "settings.backup.export.include_self_hosted_credentials",
                    category = "settings",
                    description = "Self-hosted creds",
                    supportedActions = listOf("read", "click", "toggle", "enable", "disable"),
                    protectedFromMutation = true,
                    type = AutomationTargetType.SWITCH.wireName,
                ),
            )
        }
        val engine = UiAutomationEngine.createForTesting(
            sessionManager = sm,
            lifecycleGuard = guard,
            requestRegistry = reqReg,
            hostBridge = bridge,
            clock = clock,
            targetRegistry = TargetRegistry.createForTesting(setOf(contributor)),
            navigationRegistry = NavigationRegistry.Empty,
            actionRegistry = ActionRegistry.Empty,
        )

        val serversRes = engine.act("settings.backup.export.section_servers", mapOf("action" to "enable"))
        assertFalse(serversRes.ok)
        assertEquals(AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN, serversRes.errorCode)

        val credsRes = engine.act("settings.backup.export.include_self_hosted_credentials", mapOf("action" to "click"))
        assertFalse(credsRes.ok)
        assertEquals(AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN, credsRes.errorCode)
        assertEquals(0, actionInvocations)
    }

    @Test
    fun `settings_system_background_keepalive descriptor uses button type and click action`() {
        val desc = UiTargetCatalogSpec.findTarget("settings.system.background_keepalive")
        assertNotNull(desc)
        assertEquals("button", desc!!.type)
        assertTrue(UiNavActions.CLICK in desc.supportedActions)
        assertTrue(UiNavActions.SCROLL in desc.supportedActions)
        assertFalse("toggle" in desc.supportedActions)
    }
}
