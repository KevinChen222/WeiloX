package com.amplayer.navidrome.automation.ui

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.server.ServersAndOnboardingAutomationContributor
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import com.amplayer.navidrome.ui.shell.PluginAuthLauncher
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupAndPluginAutomationFixesTest {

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

    private fun registerTarget(
        registry: UiAutomationRegistry,
        id: String,
        type: AutomationTargetType = AutomationTargetType.BUTTON,
        entryId: String? = null,
        value: String? = null,
        onClick: (() -> Unit)? = null,
        onInputText: ((String) -> Unit)? = null,
    ) {
        registry.registerTarget(
            RegisteredUiTarget(
                token = registry.nextToken(),
                targetId = id,
                role = type.wireName,
                label = id,
                dataId = null,
                entryId = entryId,
                occurrence = null,
                enabled = true,
                checked = if (type == AutomationTargetType.SWITCH) false else null,
                selected = null,
                value = value,
                interactive = true,
                onClick = onClick,
                onLongClick = null,
                onSetSlider = null,
                onInputText = onInputText,
                initialBoundsPx = Rect(10f, 10f, 300f, 80f),
            ),
        )
    }

    @Test
    fun `backup export and restore sheet overlays allow child targets while still occluding background settings rows`() = runTest {
        val registry = UiAutomationRegistry()
        val settingsContributor = SettingsAutomationContributor()
        val targetRegistry = TargetRegistry.createForTesting(setOf(settingsContributor))
        val bridge = AppUiAutomationHostBridge(
            registry = registry,
            playbackController = fakePlaybackController(),
            targetRegistry = targetRegistry,
            stepHandlers = emptySet(),
            uiDispatcher = Dispatchers.Unconfined,
        )

        var backgroundRowClicks = 0
        var toggleAllClicks = 0
        var includeCredsClicks = 0
        var restoreConfirmClicks = 0

        registerTarget(registry, "settings.backup.export", onClick = { backgroundRowClicks++ })
        registerTarget(registry, "settings.backup.import", onClick = { backgroundRowClicks++ })
        registerTarget(registry, "settings.personalization", onClick = { backgroundRowClicks++ })
        registerTarget(registry, "settings.backup.export.toggle_all", onClick = { toggleAllClicks++ })
        registerTarget(
            registry,
            "settings.backup.export.include_self_hosted_credentials",
            type = AutomationTargetType.SWITCH,
            onClick = { includeCredsClicks++ },
        )
        registerTarget(registry, "settings.backup.restore.confirm", onClick = { restoreConfirmClicks++ })

        val exportChildren = listOf(
            "settings.backup.export.sheet",
            "settings.backup.export.toggle_all",
            "settings.backup.export.section_appearance",
            "settings.backup.export.section_audio",
            "settings.backup.export.section_servers",
            "settings.backup.export.section_local_folders",
            "settings.backup.export.section_plugins",
            "settings.backup.export.include_local_scripts",
            "settings.backup.export.include_self_hosted_credentials",
            "settings.backup.export.section_listening",
            "settings.backup.export.confirm",
            "settings.backup.export.close",
        )
        for (id in exportChildren) {
            assertTrue("Missing catalog target '$id'", targetRegistry.isKnownTarget(id))
        }

        val exportOverlay = RegisteredLocalOverlay(
            token = registry.nextToken(),
            overlayId = "settings.backup.export.sheet",
            occludedTargetPrefix = "settings",
            onBack = {},
            allowedTargetPrefixes = listOf("settings.backup.export."),
        )
        registry.registerLocalOverlay(exportOverlay)

        // Background settings rows (including settings.backup.export itself!) MUST be occluded.
        assertNotNull(registry.occludingOverlayFor("settings.backup.export"))
        assertNotNull(registry.occludingOverlayFor("settings.backup.import"))
        assertNotNull(registry.occludingOverlayFor("settings.personalization"))

        // Every child inside the export sheet MUST NOT be occluded.
        for (childId in exportChildren) {
            assertNull("Export sheet child '$childId' must not be self-occluded", registry.occludingOverlayFor(childId))
        }

        val blockedRow = bridge.executeAction("settings.backup.export", UiNavActions.CLICK)
        assertFalse(blockedRow.ok)
        assertEquals(UiNavErrorCodes.STEP_FAILED, blockedRow.errorCode)
        assertEquals(0, backgroundRowClicks)

        assertTrue(bridge.executeAction("settings.backup.export.toggle_all", UiNavActions.CLICK).ok)
        assertEquals(1, toggleAllClicks)
        assertTrue(bridge.executeAction("settings.backup.export.include_self_hosted_credentials", UiNavActions.CLICK).ok)
        assertEquals(1, includeCredsClicks)

        registry.unregisterLocalOverlay(exportOverlay)
        assertNull(registry.occludingOverlayFor("settings.backup.export"))

        // Verify restore sheet overlay parity as well.
        val restoreOverlay = RegisteredLocalOverlay(
            token = registry.nextToken(),
            overlayId = "settings.backup.restore.sheet",
            occludedTargetPrefix = "settings",
            onBack = {},
            allowedTargetPrefixes = listOf("settings.backup.restore."),
        )
        registry.registerLocalOverlay(restoreOverlay)
        assertNotNull(registry.occludingOverlayFor("settings.backup.import"))
        assertNull(registry.occludingOverlayFor("settings.backup.restore.sheet"))
        assertNull(registry.occludingOverlayFor("settings.backup.restore.close"))
        assertNull(registry.occludingOverlayFor("settings.backup.restore.confirm"))
        assertTrue(bridge.executeAction("settings.backup.restore.confirm", UiNavActions.CLICK).ok)
        assertEquals(1, restoreConfirmClicks)
        registry.unregisterLocalOverlay(restoreOverlay)
    }

    @Test
    fun `TEXT_FIELD targets execute input_text cleanly and rename dialog does not self-occlude rename_field`() = runTest {
        val registry = UiAutomationRegistry()
        val targetRegistry = TargetRegistry.createForTesting(setOf(ServersAndOnboardingAutomationContributor()))
        val bridge = AppUiAutomationHostBridge(
            registry = registry,
            playbackController = fakePlaybackController(),
            targetRegistry = targetRegistry,
            stepHandlers = emptySet(),
            uiDispatcher = Dispatchers.Unconfined,
        )

        var instanceName = ""
        var renameValue = ""
        var importUrl = ""
        var variableUsername = ""

        registerTarget(
            registry,
            "servers.plugin.instance_create.name",
            type = AutomationTargetType.TEXT_FIELD,
            onInputText = { instanceName = it },
        )
        registerTarget(
            registry,
            "servers.plugin.detail.rename_field",
            type = AutomationTargetType.TEXT_FIELD,
            onInputText = { renameValue = it },
        )
        registerTarget(
            registry,
            "servers.plugin.import_url.field",
            type = AutomationTargetType.TEXT_FIELD,
            onInputText = { importUrl = it },
        )
        registerTarget(
            registry,
            "servers.plugin.variables.field",
            type = AutomationTargetType.TEXT_FIELD,
            entryId = "username",
            onInputText = { variableUsername = it },
        )

        val createRes = bridge.executeAction(
            "servers.plugin.instance_create.name",
            UiNavActions.INPUT_TEXT,
            mapOf("text" to "Home Lab"),
        )
        assertTrue(createRes.ok)
        assertTrue(createRes.actionExecuted)
        assertTrue(createRes.mutationCommitted)
        assertEquals("Home Lab", instanceName)

        // Rename dialog overlay must occlude detail rows but allow rename_field.
        val renameOverlay = RegisteredLocalOverlay(
            token = registry.nextToken(),
            overlayId = "servers.plugin.instance_rename",
            occludedTargetPrefix = "servers.plugin.detail",
            onBack = {},
            allowedTargetPrefixes = listOf(
                "servers.plugin.detail.rename_dialog",
                "servers.plugin.detail.rename_field",
            ),
        )
        registry.registerLocalOverlay(renameOverlay)
        assertNotNull(registry.occludingOverlayFor("servers.plugin.detail.variables"))
        assertNull(registry.occludingOverlayFor("servers.plugin.detail.rename_field"))

        val renameRes = bridge.executeAction(
            "servers.plugin.detail.rename_field",
            UiNavActions.INPUT_TEXT,
            mapOf("text" to "Studio NAS"),
        )
        assertTrue(renameRes.ok)
        assertEquals("Studio NAS", renameValue)
        registry.unregisterLocalOverlay(renameOverlay)

        val urlRes = bridge.executeAction(
            "servers.plugin.import_url.field",
            UiNavActions.INPUT_TEXT,
            mapOf("text" to "https://example.com/plugin.wlxplugin"),
        )
        assertTrue(urlRes.ok)
        assertEquals("https://example.com/plugin.wlxplugin", importUrl)

        val varRes = bridge.executeAction(
            "servers.plugin.variables.field",
            UiNavActions.INPUT_TEXT,
            mapOf("entryId" to "username", "text" to "alice"),
        )
        assertTrue(varRes.ok)
        assertEquals("alice", variableUsername)
    }

    @Test
    fun `dismissing PluginAuthSheet unregisters servers_plugin_auth and home-hosted sheet never occludes plugin detail`() = runTest {
        val registry = UiAutomationRegistry()
        val targetRegistry = TargetRegistry.createForTesting(setOf(ServersAndOnboardingAutomationContributor()))
        val bridge = AppUiAutomationHostBridge(
            registry = registry,
            playbackController = fakePlaybackController(),
            targetRegistry = targetRegistry,
            stepHandlers = emptySet(),
            uiDispatcher = Dispatchers.Unconfined,
        )

        var variablesRowClicks = 0
        registerTarget(registry, "servers.plugin.detail.variables", onClick = { variablesRowClicks++ })
        registerTarget(registry, "home.plugin.configure", onClick = {})

        // When PluginAuthSheet is hosted from Home, it occludes home.* but NOT servers.plugin.detail.*
        val homeAuthOverlay = RegisteredLocalOverlay(
            token = registry.nextToken(),
            overlayId = "servers.plugin.auth",
            occludedTargetPrefix = "home",
            onBack = {},
        )
        registry.registerLocalOverlay(homeAuthOverlay)
        assertNotNull(registry.occludingOverlayFor("home.plugin.configure"))
        assertNull(registry.occludingOverlayFor("servers.plugin.detail.variables"))
        registry.unregisterLocalOverlay(homeAuthOverlay)

        // When PluginAuthSheet is opened on PluginDetail, variables is occluded until dismissed.
        var sheetVisible = true
        lateinit var detailAuthOverlay: RegisteredLocalOverlay
        detailAuthOverlay = RegisteredLocalOverlay(
            token = registry.nextToken(),
            overlayId = "servers.plugin.auth",
            occludedTargetPrefix = "servers.plugin.detail",
            onBack = {
                sheetVisible = false
                registry.unregisterLocalOverlay(detailAuthOverlay)
            },
        )
        registry.registerLocalOverlay(detailAuthOverlay)
        assertNotNull(registry.occludingOverlayFor("servers.plugin.detail.variables"))
        assertNull(registry.occludingOverlayFor("servers.plugin.auth.done"))
        assertNull(registry.occludingOverlayFor("servers.plugin.variables.field"))

        val occludedClick = bridge.executeAction("servers.plugin.detail.variables", UiNavActions.CLICK)
        assertFalse(occludedClick.ok)
        assertEquals(0, variablesRowClicks)

        // Dismiss via navigation.back -> overlay unregisters immediately and variables row becomes clickable.
        val backRes = bridge.executeAction("navigation.back", UiNavActions.BACK)
        assertTrue(backRes.ok)
        assertFalse(sheetVisible)
        assertNull(registry.occludingOverlayFor("servers.plugin.detail.variables"))

        val afterDismissClick = bridge.executeAction("servers.plugin.detail.variables", UiNavActions.CLICK)
        assertTrue(afterDismissClick.ok)
        assertEquals(1, variablesRowClicks)

        // Verify PluginAuthLauncher dismiss resets visibility and initialTab cleanly.
        val launcher = PluginAuthLauncher(ServerId.forPlugin("weilox.navidrome@home"))
        launcher.open(initialTab = PluginAuthTab.VARIABLES)
        assertTrue(launcher.visible)
        assertEquals(PluginAuthTab.VARIABLES, launcher.initialTab)
        launcher.dismiss()
        assertFalse(launcher.visible)
        assertNull(launcher.initialTab)
    }
}
