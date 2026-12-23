package com.amplayer.navidrome.di

import com.amplayer.navidrome.core.source.PluginDrmLicenseResolver
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginSessionIsolator
import com.amplayer.navidrome.core.source.SourceRegistry
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Declares optional Hilt bindings for `:core:source` runtime coordinators so `:app` builds cleanly
 * both standalone and with `:core:plugin-runtime` linked.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class PluginSourceAppModule {

    @BindsOptionalOf
    abstract fun optionalPluginManager(): PluginManager

    @BindsOptionalOf
    abstract fun optionalSourceRegistry(): SourceRegistry

    @BindsOptionalOf
    abstract fun optionalPluginSessionIsolator(): PluginSessionIsolator

    @BindsOptionalOf
    abstract fun optionalPluginDrmLicenseResolver(): PluginDrmLicenseResolver

    @BindsOptionalOf
    abstract fun optionalPluginRateLimitInspector(): PluginRateLimitInspector
}
