package com.amplayer.navidrome.automation

import com.amplayer.navidrome.core.automation.spi.AutomationHostStateProvider
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class AppAutomationHostModule {

    @Binds
    @Singleton
    abstract fun bindAutomationHostStateProvider(
        impl: AppAutomationStateProvider,
    ): AutomationHostStateProvider
}
