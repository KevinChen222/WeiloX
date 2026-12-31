package com.amplayer.navidrome.core.automation.di

import android.content.Context
import android.os.SystemClock
import com.amplayer.navidrome.core.automation.agent.AgentMutationLedgerStore
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistBackend
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistToolContributors
import com.amplayer.navidrome.core.automation.agent.AgentPluginToolDispatcher
import com.amplayer.navidrome.core.automation.capture.StreamingDiagnosticsZipPackager
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSourceSampler
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsSnapshotReader
import com.amplayer.navidrome.core.automation.protocol.CommittedMutationRecorder
import com.amplayer.navidrome.core.automation.registry.AutomationActionAdapter
import com.amplayer.navidrome.core.automation.registry.AutomationToolContributor
import com.amplayer.navidrome.core.automation.registry.NavigationNodeContributor
import com.amplayer.navidrome.core.automation.registry.NavigationStepHandler
import com.amplayer.navidrome.core.automation.registry.TargetCatalogContributor
import com.amplayer.navidrome.core.automation.session.AdbPreAuthStore
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.spi.AutomationCommandExtension
import com.amplayer.navidrome.core.automation.spi.AutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateProvider
import com.amplayer.navidrome.core.automation.spi.DefaultAutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import dagger.Binds
import dagger.BindsOptionalOf
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import dagger.multibindings.Multibinds
import java.io.File
import javax.inject.Qualifier
import javax.inject.Singleton

/**
 * Qualifier identifying the private cache directory storing diagnostics ZIP bundles.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class DiagnosticsCacheDir

/**
 * Qualifier identifying the short-term sanitized mutation ledger file under `context.noBackupFilesDir`.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class MutationLedgerFile

/**
 * Hilt DI module wiring `:core:automation` clock, pre-auth store, and optional/multibound host SPI contracts.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AutomationModule {

    @Binds
    @Singleton
    abstract fun bindDiagnosticsCatalog(
        impl: DefaultAutomationDiagnosticsCatalog,
    ): AutomationDiagnosticsCatalog

    @BindsOptionalOf
    abstract fun bindOptionalHostStateProvider(): AutomationHostStateProvider

    @BindsOptionalOf
    abstract fun bindOptionalCommittedMutationRecorder(): CommittedMutationRecorder

    @BindsOptionalOf
    abstract fun bindUiAutomationHostBridge(): UiAutomationHostBridge

    @BindsOptionalOf
    abstract fun bindOptionalPluginDiagnosticLogger(): PluginDiagnosticLogger

    @BindsOptionalOf
    abstract fun bindOptionalAgentPlaylistBackend(): AgentPlaylistBackend

    @BindsOptionalOf
    abstract fun bindOptionalSyncMarkerAlignmentVerifier(): com.amplayer.navidrome.core.automation.capture.SyncMarkerAlignmentVerifier

    @Multibinds
    abstract fun bindDiagnosticsSources(): Set<DiagnosticsSource>

    @Multibinds
    abstract fun bindCommandExtensions(): Set<AutomationCommandExtension>

    @Multibinds
    abstract fun bindTargetCatalogContributors(): Set<TargetCatalogContributor>

    @Multibinds
    abstract fun bindNavigationNodeContributors(): Set<NavigationNodeContributor>

    @Multibinds
    abstract fun bindNavigationStepHandlers(): Set<NavigationStepHandler>

    @Multibinds
    abstract fun bindAutomationActionAdapters(): Set<AutomationActionAdapter>

    @Multibinds
    abstract fun bindAutomationToolContributors(): Set<AutomationToolContributor>

    @Multibinds
    abstract fun bindDiagnosticsFrameSourceSamplers(): Set<DiagnosticsFrameSourceSampler>

    companion object {
        @Provides
        @Singleton
        fun provideMonotonicClock(): MonotonicClock = MonotonicClock {
            SystemClock.elapsedRealtime()
        }

        @Provides
        @Singleton
        @DiagnosticsCacheDir
        fun provideDiagnosticsCacheDir(
            @ApplicationContext context: Context,
        ): File = File(context.cacheDir, StreamingDiagnosticsZipPackager.CACHE_DIR_NAME)

        @Provides
        @Singleton
        fun provideAdbPreAuthStore(
            @ApplicationContext context: Context,
        ): AdbPreAuthStore = AdbPreAuthStore(
            storageFile = File(context.noBackupFilesDir, AdbPreAuthStore.FILE_NAME),
        )

        @Provides
        @Singleton
        @MutationLedgerFile
        fun provideMutationLedgerFile(
            @ApplicationContext context: Context,
        ): File = File(context.noBackupFilesDir, AgentMutationLedgerStore.FILE_NAME)

        @Provides
        @IntoSet
        fun provideListSourcesTool(dispatcher: AgentPluginToolDispatcher): AutomationToolContributor =
            AgentPlaylistToolContributors.listSources(dispatcher)

        @Provides
        @IntoSet
        fun provideSearchCatalogTool(dispatcher: AgentPluginToolDispatcher): AutomationToolContributor =
            AgentPlaylistToolContributors.searchCatalog(dispatcher)

        @Provides
        @IntoSet
        fun provideListUserPlaylistsTool(dispatcher: AgentPluginToolDispatcher): AutomationToolContributor =
            AgentPlaylistToolContributors.listUserPlaylists(dispatcher)

        @Provides
        @IntoSet
        fun provideGetPlaylistTracksTool(dispatcher: AgentPluginToolDispatcher): AutomationToolContributor =
            AgentPlaylistToolContributors.getPlaylistTracks(dispatcher)

        @Provides
        @IntoSet
        fun provideCreatePlaylistTool(dispatcher: AgentPluginToolDispatcher): AutomationToolContributor =
            AgentPlaylistToolContributors.createPlaylist(dispatcher)

        @Provides
        @IntoSet
        fun provideModifyPlaylistTracksTool(dispatcher: AgentPluginToolDispatcher): AutomationToolContributor =
            AgentPlaylistToolContributors.modifyPlaylistTracks(dispatcher)

        @Provides
        @IntoSet
        fun provideDiagnosticsSnapshotTool(reader: DiagnosticsSnapshotReader): AutomationToolContributor =
            reader.asToolContributor()
    }
}
