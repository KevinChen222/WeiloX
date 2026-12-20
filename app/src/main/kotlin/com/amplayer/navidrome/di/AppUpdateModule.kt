package com.amplayer.navidrome.di

import android.content.Context
import android.os.Build
import com.amplayer.navidrome.BuildConfig
import com.amplayer.navidrome.core.subsonic.SharedOkHttpClient
import com.amplayer.navidrome.update.AndroidAppUpdateInstaller
import com.amplayer.navidrome.update.AppUpdateInstaller
import com.amplayer.navidrome.update.AppUpdateRepository
import com.amplayer.navidrome.update.GitHubUpdateRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import okhttp3.OkHttpClient

@Module
@InstallIn(SingletonComponent::class)
internal object AppUpdateProvidesModule {

    @Provides
    @Singleton
    fun provideAppUpdateRepository(
        @SharedOkHttpClient sharedOkHttpClient: OkHttpClient,
        @ApplicationContext context: Context,
    ): AppUpdateRepository = GitHubUpdateRepository(
        okHttpClient = sharedOkHttpClient,
        cacheRootDir = context.cacheDir,
        currentVersionName = BuildConfig.VERSION_NAME,
        supportedAbisProvider = { Build.SUPPORTED_ABIS.toList() },
    )
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class AppUpdateBindingsModule {

    @Binds
    @Singleton
    abstract fun bindAppUpdateInstaller(
        impl: AndroidAppUpdateInstaller,
    ): AppUpdateInstaller
}
