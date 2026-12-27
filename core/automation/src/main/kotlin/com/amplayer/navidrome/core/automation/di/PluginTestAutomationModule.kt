package com.amplayer.navidrome.core.automation.di

import com.amplayer.navidrome.core.automation.plugintest.BuiltInPluginContractTestContributor
import com.amplayer.navidrome.core.automation.plugintest.BuiltInPluginIntegrationTestContributor
import com.amplayer.navidrome.core.automation.plugintest.BuiltInPluginRuntimeTestContributor
import com.amplayer.navidrome.core.automation.plugintest.PluginIntegrationTestSpi
import com.amplayer.navidrome.core.automation.plugintest.PluginPlaybackTestSpi
import com.amplayer.navidrome.core.automation.plugintest.PluginTestCaseContributor
import com.amplayer.navidrome.core.automation.plugintest.PluginTestRuntimeSpi
import com.amplayer.navidrome.core.automation.plugintest.PluginTestToolContributors
import com.amplayer.navidrome.core.automation.plugintest.PluginTestToolDispatcher
import com.amplayer.navidrome.core.automation.registry.AutomationToolContributor
import dagger.Binds
import dagger.BindsOptionalOf
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import dagger.multibindings.Multibinds

/**
 * Hilt DI module wiring optional host SPIs for plugin testing, distributed `@IntoSet`
 * [PluginTestCaseContributor] bindings, and all 13 `plugin.*` [AutomationToolContributor]s.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class PluginTestAutomationModule {

    @BindsOptionalOf
    abstract fun bindOptionalPluginTestRuntimeSpi(): PluginTestRuntimeSpi

    @BindsOptionalOf
    abstract fun bindOptionalPluginPlaybackTestSpi(): PluginPlaybackTestSpi

    @BindsOptionalOf
    abstract fun bindOptionalPluginIntegrationTestSpi(): PluginIntegrationTestSpi

    @Multibinds
    abstract fun bindPluginTestCaseContributors(): Set<PluginTestCaseContributor>

    @Binds
    @IntoSet
    abstract fun bindBuiltInContractTestContributor(
        impl: BuiltInPluginContractTestContributor,
    ): PluginTestCaseContributor

    @Binds
    @IntoSet
    abstract fun bindBuiltInRuntimeTestContributor(
        impl: BuiltInPluginRuntimeTestContributor,
    ): PluginTestCaseContributor

    @Binds
    @IntoSet
    abstract fun bindBuiltInIntegrationTestContributor(
        impl: BuiltInPluginIntegrationTestContributor,
    ): PluginTestCaseContributor

    companion object {
        @Provides
        @IntoSet
        fun providePluginListTool(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
            PluginTestToolContributors.pluginList(dispatcher)

        @Provides
        @IntoSet
        fun providePluginInspectTool(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
            PluginTestToolContributors.pluginInspect(dispatcher)

        @Provides
        @IntoSet
        fun providePluginCapabilitiesTool(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
            PluginTestToolContributors.pluginCapabilities(dispatcher)

        @Provides
        @IntoSet
        fun providePluginTestCatalogTool(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
            PluginTestToolContributors.pluginTestCatalog(dispatcher)

        @Provides
        @IntoSet
        fun providePluginTestSchemaTool(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
            PluginTestToolContributors.pluginTestSchema(dispatcher)

        @Provides
        @IntoSet
        fun providePluginTestRunTool(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
            PluginTestToolContributors.pluginTestRun(dispatcher)

        @Provides
        @IntoSet
        fun providePluginTestSuiteTool(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
            PluginTestToolContributors.pluginTestSuite(dispatcher)

        @Provides
        @IntoSet
        fun providePluginTestStatusTool(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
            PluginTestToolContributors.pluginTestStatus(dispatcher)

        @Provides
        @IntoSet
        fun providePluginTestResultTool(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
            PluginTestToolContributors.pluginTestResult(dispatcher)

        @Provides
        @IntoSet
        fun providePluginTestCancelTool(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
            PluginTestToolContributors.pluginTestCancel(dispatcher)

        @Provides
        @IntoSet
        fun providePluginTestReportTool(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
            PluginTestToolContributors.pluginTestReport(dispatcher)

        @Provides
        @IntoSet
        fun providePluginTestEntityMetaTool(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
            PluginTestToolContributors.pluginTestEntityMeta(dispatcher)

        @Provides
        @IntoSet
        fun providePluginLogsTool(dispatcher: PluginTestToolDispatcher): AutomationToolContributor =
            PluginTestToolContributors.pluginLogs(dispatcher)
    }
}
