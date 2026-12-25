package com.amplayer.navidrome.migration

import com.amplayer.navidrome.ui.server.LegacyMigrationUiBridge
import dagger.Binds
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Wires legacy Subsonic migration SPI bridges into Hilt's [SingletonComponent].
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class LegacyMigrationModule {

    @BindsOptionalOf
    abstract fun optionalLegacyDatabaseRemapper(): LegacyDatabaseRemapper

    @Binds
    @Singleton
    abstract fun bindLegacyDatabaseRemapper(
        impl: RoomLegacyDatabaseRemapper,
    ): LegacyDatabaseRemapper

    @Binds
    @Singleton
    abstract fun bindLegacyMigrationUiBridge(
        impl: CoordinatorLegacyMigrationUiBridge,
    ): LegacyMigrationUiBridge
}
