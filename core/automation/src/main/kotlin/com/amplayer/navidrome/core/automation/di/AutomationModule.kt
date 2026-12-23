package com.amplayer.navidrome.core.automation.di

import android.content.Context
import android.os.SystemClock
import com.amplayer.navidrome.core.automation.protocol.CommittedMutationRecorder
import com.amplayer.navidrome.core.automation.registry.AutomationActionAdapter
import com.amplayer.navidrome.core.automation.registry.AutomationToolContributor
import com.amplayer.navidrome.core.automation.registry.NavigationNodeContributor
import com.amplayer.navidrome.core.automation.registry.TargetCatalogContributor
import com.amplayer.navidrome.core.automation.session.AdbPreAuthStore
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.spi.AutomationCommandExtension
import com.amplayer.navidrome.core.automation.spi.AutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateProvider
import com.amplayer.navidrome.core.automation.spi.DefaultAutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import dagger.Binds
import dagger.BindsOptionalOf
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds
import java.io.File
import javax.inject.Singleton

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

    @Multibinds
    abstract fun bindDiagnosticsSources(): Set<DiagnosticsSource>

    @Multibinds
    abstract fun bindCommandExtensions(): Set<AutomationCommandExtension>

    @Multibinds
    abstract fun bindTargetCatalogContributors(): Set<TargetCatalogContributor>

    @Multibinds
    abstract fun bindNavigationNodeContributors(): Set<NavigationNodeContributor>

    @Multibinds
    abstract fun bindAutomationActionAdapters(): Set<AutomationActionAdapter>

    @Multibinds
    abstract fun bindAutomationToolContributors(): Set<AutomationToolContributor>

    companion object {
        @Provides
        @Singleton
        fun provideMonotonicClock(): MonotonicClock = MonotonicClock {
            SystemClock.elapsedRealtime()
        }

        @Provides
        @Singleton
        fun provideAdbPreAuthStore(
            @ApplicationContext context: Context,
        ): AdbPreAuthStore = AdbPreAuthStore(
            storageFile = File(context.noBackupFilesDir, AdbPreAuthStore.FILE_NAME),
        )
    }
}
