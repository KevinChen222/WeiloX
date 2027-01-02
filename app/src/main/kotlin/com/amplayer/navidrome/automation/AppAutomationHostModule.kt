package com.amplayer.navidrome.automation

import com.amplayer.navidrome.automation.agent.AppAgentPlaylistBackend
import com.amplayer.navidrome.automation.diagnostics.FrameTimingDiagnosticSource
import com.amplayer.navidrome.automation.diagnostics.NavTransitionDiagnosticSource
import com.amplayer.navidrome.automation.ui.AppUiAutomationHostBridge
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistBackend
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSourceSampler
import com.amplayer.navidrome.core.automation.registry.NavigationNodeContributor
import com.amplayer.navidrome.core.automation.registry.TargetCatalogContributor
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateProvider
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.ui.library.LibraryAutomationContributor
import com.amplayer.navidrome.ui.player.PlayerAutomationContributor
import com.amplayer.navidrome.ui.plugin.PluginAutomationContributor
import com.amplayer.navidrome.ui.server.ServersAndOnboardingAutomationContributor
import com.amplayer.navidrome.ui.settings.HifiDspAutomationContributor
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class AppAutomationHostModule {

    @Binds
    @Singleton
    abstract fun bindAutomationHostStateProvider(
        impl: AppAutomationStateProvider,
    ): AutomationHostStateProvider

    @Binds
    @Singleton
    abstract fun bindUiAutomationHostBridge(
        impl: AppUiAutomationHostBridge,
    ): UiAutomationHostBridge

    @Binds
    @Singleton
    abstract fun bindAgentPlaylistBackend(
        impl: AppAgentPlaylistBackend,
    ): AgentPlaylistBackend

    @Binds
    @IntoSet
    abstract fun bindSettingsTargetContributor(impl: SettingsAutomationContributor): TargetCatalogContributor

    @Binds
    @IntoSet
    abstract fun bindSettingsNavContributor(impl: SettingsAutomationContributor): NavigationNodeContributor

    @Binds
    @IntoSet
    abstract fun bindHifiDspTargetContributor(impl: HifiDspAutomationContributor): TargetCatalogContributor

    @Binds
    @IntoSet
    abstract fun bindHifiDspNavContributor(impl: HifiDspAutomationContributor): NavigationNodeContributor

    @Binds
    @IntoSet
    abstract fun bindPlayerTargetContributor(impl: PlayerAutomationContributor): TargetCatalogContributor

    @Binds
    @IntoSet
    abstract fun bindPlayerNavContributor(impl: PlayerAutomationContributor): NavigationNodeContributor

    @Binds
    @IntoSet
    abstract fun bindLibraryTargetContributor(impl: LibraryAutomationContributor): TargetCatalogContributor

    @Binds
    @IntoSet
    abstract fun bindLibraryNavContributor(impl: LibraryAutomationContributor): NavigationNodeContributor

    @Binds
    @IntoSet
    abstract fun bindPluginTargetContributor(impl: PluginAutomationContributor): TargetCatalogContributor

    @Binds
    @IntoSet
    abstract fun bindPluginNavContributor(impl: PluginAutomationContributor): NavigationNodeContributor

    @Binds
    @IntoSet
    abstract fun bindServersAndOnboardingTargetContributor(impl: ServersAndOnboardingAutomationContributor): TargetCatalogContributor

    @Binds
    @IntoSet
    abstract fun bindServersAndOnboardingNavContributor(impl: ServersAndOnboardingAutomationContributor): NavigationNodeContributor

    @Binds
    @IntoSet
    abstract fun bindNavTransitionDiagnosticSource(impl: NavTransitionDiagnosticSource): DiagnosticsSource

    @Binds
    @IntoSet
    abstract fun bindNavTransitionFrameSampler(impl: NavTransitionDiagnosticSource): DiagnosticsFrameSourceSampler

    @Binds
    @IntoSet
    abstract fun bindFrameTimingDiagnosticSource(impl: FrameTimingDiagnosticSource): DiagnosticsSource

    @Binds
    @IntoSet
    abstract fun bindFrameTimingFrameSampler(impl: FrameTimingDiagnosticSource): DiagnosticsFrameSourceSampler
}
