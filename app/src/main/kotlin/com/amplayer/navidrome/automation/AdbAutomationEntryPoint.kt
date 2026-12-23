package com.amplayer.navidrome.automation

import com.amplayer.navidrome.core.automation.capture.DiagnosticsSessionCoordinator
import com.amplayer.navidrome.core.automation.mcp.LoopbackMcpServer
import com.amplayer.navidrome.core.automation.plugins.AdbPluginInstallCoordinator
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.AdbPreAuthStore
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.transport.DebugProviderDispatcher
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface AdbAutomationEntryPoint {
    fun debugProviderDispatcher(): DebugProviderDispatcher
    fun adbAutomationSessionManager(): AdbAutomationSessionManager
    fun automationLifecycleGuard(): AutomationLifecycleGuard
    fun adbPluginInstallCoordinator(): AdbPluginInstallCoordinator
    fun adbPreAuthSessionController(): AdbPreAuthSessionController
    fun adbPreAuthStore(): AdbPreAuthStore
    fun diagnosticsSessionCoordinator(): DiagnosticsSessionCoordinator
    fun loopbackMcpServer(): LoopbackMcpServer
}
