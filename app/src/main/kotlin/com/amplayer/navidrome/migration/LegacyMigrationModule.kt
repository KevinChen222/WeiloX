package com.amplayer.navidrome.migration

import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Declares an optional Hilt binding for [LegacyDatabaseRemapper] so `:app` compiles with
 * [LegacyDatabaseRemapper.NoOp] until the Room remapper binding is wired in.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class LegacyMigrationModule {

    @BindsOptionalOf
    abstract fun optionalLegacyDatabaseRemapper(): LegacyDatabaseRemapper
}
