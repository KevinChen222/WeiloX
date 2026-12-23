package com.amplayer.navidrome.core.automation.capture

import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiVisibleElement
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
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
import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticTap
import com.amplayer.navidrome.core.source.PluginDiagnosticTapHandle
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipInputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsPluginLogTapTest {

    private class FakePluginLogger : PluginDiagnosticLogger {
        private val taps = CopyOnWriteArrayList<PluginDiagnosticTap>()
        val activeTapCount: Int get() = taps.size

        override fun log(
            level: PluginLogLevel,
            category: PluginLogCategory,
            pluginId: String?,
            event: String,
            message: String,
            detail: String?,
        ) {
            val entry = PluginDiagnosticLogEntry(
                timestampEpochMs = 1_700_000_000_000L,
                level = level,
                category = category,
                pluginId = pluginId,
                event = event,
                message = message,
                detail = detail,
                monotonicNanos = System.nanoTime(),
                seq = 1L,
            )
            for (tap in taps) tap.onEntry(entry)
        }

        override fun snapshot(pluginId: String?, limit: Int): List<PluginDiagnosticLogEntry> = emptyList()
        override fun entryCount(pluginId: String?): Int = 0
        override fun clear(pluginId: String?) = Unit

        override fun registerTap(tap: PluginDiagnosticTap): PluginDiagnosticTapHandle {
            taps.add(tap)
            return PluginDiagnosticTapHandle { taps.remove(tap) }
        }
    }

    @Test
    fun `trace session captures live plugin diagnostic logs into logs jsonl and detaches tap on finish`() = runTest {
        val tempDir = Files.createTempDirectory("diag_plugin_tap_test").toFile()
        try {
            var nowMs = 1_000L
            val clock = MonotonicClock { nowMs }
            val sessionManager = AdbAutomationSessionManager(clock)
            sessionManager.startSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.DIAGNOSTICS))

            val lifecycleGuard = AutomationLifecycleGuard(sessionManager, clock)
            lifecycleGuard.onForegroundChanged(true)
            lifecycleGuard.onWindowFocusChanged(true)
            lifecycleGuard.onKeyguardLockedChanged(false)
            lifecycleGuard.onInteractiveChanged(true)

            val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
            val bridge = object : UiAutomationHostBridge {
                override fun currentSnapshot() = UiHostSnapshot(revision = 1L, currentPage = "home", currentTab = "home")
                override fun listVisibleElements() = emptyList<UiVisibleElement>()
                override suspend fun listChildren(parentId: String, params: Map<String, String>) = UiChildrenPage()
                override suspend fun executeStep(step: UiNavStepSpec) = UiStepExecutionOutcome(ok = true, newPage = step.to)
                override suspend fun waitForSettled(timeoutMs: Long) = true
                override suspend fun inspectTarget(targetId: String, params: Map<String, String>) =
                    UiTargetInspection(found = true, visible = true, enabled = true, settled = true)
                override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>) =
                    UiActionExecutionOutcome(ok = true, actionExecuted = true)
            }
            val uiEngine = UiAutomationEngine.createForTesting(sessionManager, lifecycleGuard, registry, bridge, clock)
            val packager = StreamingDiagnosticsZipPackager.createForTesting(tempDir, clock)
            val pluginLogger = FakePluginLogger()
            val coordinator = DiagnosticsSessionCoordinator.createForTesting(
                sessionManager = sessionManager,
                lifecycleGuard = lifecycleGuard,
                requestRegistry = registry,
                uiEngine = uiEngine,
                zipPackager = packager,
                clock = clock,
                pluginDiagnosticLogger = pluginLogger,
            )

            val prep = coordinator.prepare(targetId = null, extras = mapOf("capture" to "trace", "requestId" to "req-plog-1"))
            assertTrue(prep is DiagnosticsPrepareOutcome.Ready)
            assertEquals(1, pluginLogger.activeTapCount)

            pluginLogger.log(
                level = PluginLogLevel.INFO,
                category = PluginLogCategory.HTTP,
                pluginId = "demo-source",
                event = "http_ok",
                message = "Fetched playlist tracks",
                detail = "status=200",
            )

            nowMs += 50L
            val startOutcome = coordinator.start("req-plog-1")
            assertTrue(startOutcome is DiagnosticsStartOutcome.Completed)
            assertEquals(0, pluginLogger.activeTapCount)

            val zipBytes = ByteArrayOutputStream()
            val streamRes = coordinator.streamArtifactsZip("req-plog-1", zipBytes)
            assertEquals(ArtifactStreamOutcome.Streamed, streamRes)

            val entries = readZipTextEntries(zipBytes.toByteArray())
            val logsJsonl = entries[StreamingDiagnosticsZipPackager.FILE_LOGS_JSONL].orEmpty()
            assertTrue("Expected plugin log in logs.jsonl, got: $logsJsonl", logsJsonl.contains("demo-source"))
            assertTrue(logsJsonl.contains("Fetched playlist tracks"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun readZipTextEntries(bytes: ByteArray): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                result[entry.name] = zis.readBytes().toString(Charsets.UTF_8)
                zis.closeEntry()
            }
        }
        return result
    }
}
