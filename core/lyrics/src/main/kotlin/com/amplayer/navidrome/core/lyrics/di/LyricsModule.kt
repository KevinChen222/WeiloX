package com.amplayer.navidrome.core.lyrics.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.amplayer.navidrome.core.database.LyricsCacheRepository
import com.amplayer.navidrome.core.lyrics.data.DataStoreLyricsPreferencesRepository
import com.amplayer.navidrome.core.lyrics.data.DefaultLyricsRepository
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.lyrics.data.LyricsRepository
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.lyrics.provider.AmllTtmlDbLyricsProvider
import com.amplayer.navidrome.core.lyrics.provider.EmbeddedLyricsReader
import com.amplayer.navidrome.core.lyrics.provider.EmbeddedTagLyricsProvider
import com.amplayer.navidrome.core.lyrics.provider.LrcLibLyricsProvider
import com.amplayer.navidrome.core.lyrics.provider.LyricsProvider
import com.amplayer.navidrome.core.lyrics.provider.OpenSubsonicLyricsProvider
import com.amplayer.navidrome.core.subsonic.SharedOkHttpClient
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Qualifier
import javax.inject.Singleton
import okhttp3.OkHttpClient

@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class LyricsPreferencesDataStore

@Module
@InstallIn(SingletonComponent::class)
internal object LyricsModule {

    private const val LYRICS_PREFERENCES_FILE = "amplayer_lyrics_preferences"

    @Provides
    @Singleton
    @LyricsPreferencesDataStore
    internal fun provideLyricsPreferencesDataStore(
        @ApplicationContext context: Context,
    ): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        produceFile = { context.preferencesDataStoreFile(LYRICS_PREFERENCES_FILE) },
    )

    @Provides
    @Singleton
    fun provideLyricsParserRegistry(): LyricsParserRegistry = LyricsParserRegistry()

    @Provides
    @Singleton
    fun provideLyricsPreferencesRepository(
        @LyricsPreferencesDataStore dataStore: DataStore<Preferences>,
    ): LyricsPreferencesRepository = DataStoreLyricsPreferencesRepository(dataStore)

    @Provides
    @Singleton
    fun provideDefaultEmbeddedLyricsReader(): EmbeddedLyricsReader = EmbeddedLyricsReader { null }

    @Provides
    @Singleton
    @IntoSet
    fun provideOpenSubsonicLyricsProvider(
        subsonicApiClient: SubsonicApiClient,
        parserRegistry: LyricsParserRegistry,
    ): LyricsProvider = OpenSubsonicLyricsProvider(
        subsonicApiClient = subsonicApiClient,
        parserRegistry = parserRegistry,
    )

    @Provides
    @Singleton
    @IntoSet
    fun provideEmbeddedTagLyricsProvider(
        reader: EmbeddedLyricsReader,
        parserRegistry: LyricsParserRegistry,
    ): LyricsProvider = EmbeddedTagLyricsProvider(
        reader = reader,
        parserRegistry = parserRegistry,
    )

    @Provides
    @Singleton
    @IntoSet
    fun provideAmllTtmlDbLyricsProvider(
        @SharedOkHttpClient okHttpClient: OkHttpClient,
        parserRegistry: LyricsParserRegistry,
    ): LyricsProvider = AmllTtmlDbLyricsProvider(
        okHttpClient = okHttpClient,
        parserRegistry = parserRegistry,
    )

    @Provides
    @Singleton
    @IntoSet
    fun provideLrcLibLyricsProvider(
        @SharedOkHttpClient okHttpClient: OkHttpClient,
        parserRegistry: LyricsParserRegistry,
    ): LyricsProvider = LrcLibLyricsProvider(
        okHttpClient = okHttpClient,
        parserRegistry = parserRegistry,
    )

    @Provides
    @Singleton
    fun provideLyricsRepository(
        cacheRepository: LyricsCacheRepository,
        preferencesRepository: LyricsPreferencesRepository,
        providers: Set<@JvmSuppressWildcards LyricsProvider>,
    ): LyricsRepository = DefaultLyricsRepository(
        cacheRepository = cacheRepository,
        preferencesRepository = preferencesRepository,
        providers = providers,
    )
}
