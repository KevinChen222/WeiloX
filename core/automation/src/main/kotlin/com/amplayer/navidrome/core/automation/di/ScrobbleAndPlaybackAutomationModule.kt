package com.amplayer.navidrome.core.automation.di

import com.amplayer.navidrome.core.automation.plugintest.PlaybackControlSpi
import com.amplayer.navidrome.core.automation.plugintest.PlaybackControlToolContributors
import com.amplayer.navidrome.core.automation.plugintest.PlaybackControlToolDispatcher
import com.amplayer.navidrome.core.automation.plugintest.PluginTestCaseContributor
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleAutomationSpi
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleAutomationToolContributors
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleAutomationToolDispatcher
import com.amplayer.navidrome.core.automation.plugintest.ScrobblePlaybackE2eTestContributor
import com.amplayer.navidrome.core.automation.registry.AutomationToolContributor
import dagger.Binds
import dagger.BindsOptionalOf
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/**
 * Hilt DI module wiring optional host SPIs and `@IntoSet` contributors for `scrobble.*`,
 * `runtime.playback.scrobble_e2e`, and `playback.control`.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class ScrobbleAndPlaybackAutomationModule {

    @BindsOptionalOf
    abstract fun bindOptionalScrobbleAutomationSpi(): ScrobbleAutomationSpi

    @BindsOptionalOf
    abstract fun bindOptionalPlaybackControlSpi(): PlaybackControlSpi

    @Binds
    @IntoSet
    abstract fun bindScrobblePlaybackE2eTestContributor(
        impl: ScrobblePlaybackE2eTestContributor,
    ): PluginTestCaseContributor

    companion object {
        @Provides
        @IntoSet
        fun provideScrobbleStatusTool(
            dispatcher: ScrobbleAutomationToolDispatcher,
        ): AutomationToolContributor = ScrobbleAutomationToolContributors.scrobbleStatus(dispatcher)

        @Provides
        @IntoSet
        fun provideScrobbleFlushTool(
            dispatcher: ScrobbleAutomationToolDispatcher,
        ): AutomationToolContributor = ScrobbleAutomationToolContributors.scrobbleFlush(dispatcher)

        @Provides
        @IntoSet
        fun provideScrobbleOutboxClearTool(
            dispatcher: ScrobbleAutomationToolDispatcher,
        ): AutomationToolContributor = ScrobbleAutomationToolContributors.scrobbleOutboxClear(dispatcher)

        @Provides
        @IntoSet
        fun provideRuntimePlaybackScrobbleE2eTool(
            dispatcher: ScrobbleAutomationToolDispatcher,
        ): AutomationToolContributor = ScrobbleAutomationToolContributors.runtimePlaybackScrobbleE2e(dispatcher)

        @Provides
        @IntoSet
        fun providePlaybackControlTool(
            dispatcher: PlaybackControlToolDispatcher,
        ): AutomationToolContributor = PlaybackControlToolContributors.playbackControl(dispatcher)
    }
}
