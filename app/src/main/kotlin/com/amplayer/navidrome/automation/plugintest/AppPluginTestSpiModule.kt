package com.amplayer.navidrome.automation.plugintest

import com.amplayer.navidrome.core.automation.plugintest.PluginIntegrationTestSpi
import com.amplayer.navidrome.core.automation.plugintest.PluginPlaybackTestSpi
import com.amplayer.navidrome.core.automation.plugintest.PluginTestRuntimeSpi
import com.amplayer.navidrome.core.pluginruntime.testing.PluginRuntimeTestBridge
import dagger.Binds
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Hilt DI module binding the host `:app` implementations of [PluginTestRuntimeSpi],
 * [PluginPlaybackTestSpi], and [PluginIntegrationTestSpi] into the singleton automation graph.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AppPluginTestSpiModule {

    @BindsOptionalOf
    abstract fun optionalPluginRuntimeTestBridge(): PluginRuntimeTestBridge

    @Binds
    @Singleton
    abstract fun bindPluginTestRuntimeSpi(
        impl: AppPluginTestRuntimeSpi,
    ): PluginTestRuntimeSpi

    @Binds
    @Singleton
    abstract fun bindPluginPlaybackTestSpi(
        impl: AppPluginPlaybackTestSpi,
    ): PluginPlaybackTestSpi

    @Binds
    @Singleton
    abstract fun bindPluginIntegrationTestSpi(
        impl: AppPluginIntegrationTestSpi,
    ): PluginIntegrationTestSpi
}
