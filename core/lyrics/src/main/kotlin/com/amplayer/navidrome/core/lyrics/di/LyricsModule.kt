package com.amplayer.navidrome.core.lyrics.di

import android.content.Context
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.LyricsCacheRepository
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.lyrics.data.DataStoreLyricsPreferencesRepository
import com.amplayer.navidrome.core.lyrics.data.DefaultLyricsRepository
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.lyrics.data.LyricsRepository
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.lyrics.provider.AmllTtmlDbLyricsProvider
import com.amplayer.navidrome.core.lyrics.provider.EmbeddedAudioLyricsExtractor
import com.amplayer.navidrome.core.lyrics.provider.EmbeddedLyricsReader
import com.amplayer.navidrome.core.lyrics.provider.EmbeddedTagLyricsProvider
import com.amplayer.navidrome.core.lyrics.provider.LrcLibLyricsProvider
import com.amplayer.navidrome.core.lyrics.provider.LyricsProvider
import com.amplayer.navidrome.core.lyrics.provider.OpenSubsonicLyricsProvider
import com.amplayer.navidrome.core.lyrics.provider.PluginLyricsProvider
import com.amplayer.navidrome.core.source.PluginLyricsResolver
import com.amplayer.navidrome.core.subsonic.SharedOkHttpClient
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import dagger.BindsOptionalOf
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.io.File
import java.io.FileInputStream
import java.util.Optional
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    fun provideDefaultEmbeddedLyricsReader(
        @ApplicationContext context: Context,
        offlineDownloadStore: OfflineDownloadStore,
    ): EmbeddedLyricsReader = EmbeddedLyricsReader { song ->
        withContext(Dispatchers.IO) {
            val localPath = song.path?.takeIf { it.isNotBlank() }
            if (song.serverId.isLocalFolderId && localPath != null) {
                readLyricsFromLocalSource(context, localPath)?.let { return@withContext it }
            }
            val downloaded = offlineDownloadStore.getDownload(song.serverId, song.id)
            if (downloaded != null && downloaded.status == DownloadStatus.COMPLETED && downloaded.localFilePath.isNotBlank()) {
                readLyricsFromLocalSource(context, downloaded.localFilePath)?.let { return@withContext it }
            }
            null
        }
    }

    private fun readLyricsFromLocalSource(context: Context, uriOrPath: String): String? {
        val trimmed = uriOrPath.trim()
        if (trimmed.isEmpty()) return null

        val directFile = when {
            trimmed.startsWith("file://") -> runCatching { Uri.parse(trimmed).path?.let(::File) }.getOrNull()
            trimmed.startsWith("/") -> File(trimmed)
            else -> null
        }
        if (directFile != null && directFile.isFile) {
            readDirectSidecarLyrics(directFile)?.let { return it }
            return EmbeddedAudioLyricsExtractor.read(directFile)
        }

        if (trimmed.startsWith("content://")) {
            val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return null
            val viaChannel = runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).use { fis ->
                        val ch = fis.channel
                        if (ch.size() > 0L) EmbeddedAudioLyricsExtractor.read(ch) else null
                    }
                }
            }.getOrNull()
            if (!viaChannel.isNullOrBlank()) return viaChannel
            return runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    EmbeddedAudioLyricsExtractor.read(stream)
                }
            }.getOrNull()
        }
        return null
    }

    private fun readDirectSidecarLyrics(audioFile: File): String? {
        val parent = audioFile.parentFile ?: return null
        val base = audioFile.nameWithoutExtension
        for (ext in SIDECAR_LYRIC_EXTENSIONS) {
            val candidate = File(parent, "$base.$ext")
            if (candidate.isFile && candidate.canRead() && candidate.length() in 1L..2_097_152L) {
                val text = runCatching { candidate.readText(Charsets.UTF_8) }.getOrNull()?.trim()
                if (!text.isNullOrEmpty()) return text
            }
        }
        return null
    }

    private val SIDECAR_LYRIC_EXTENSIONS = listOf("ttml", "elrc", "lrc", "srt")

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
    fun providePluginLyricsProvider(
        pluginLyricsResolver: Optional<PluginLyricsResolver>,
        parserRegistry: LyricsParserRegistry,
    ): LyricsProvider = PluginLyricsProvider(
        pluginLyricsResolver = pluginLyricsResolver.orElse(null),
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
        otherCacheRepository: OtherCacheRepository,
    ): LyricsRepository = DefaultLyricsRepository(
        cacheRepository = cacheRepository,
        preferencesRepository = preferencesRepository,
        providers = providers,
        otherCacheRepository = otherCacheRepository,
    )
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class LyricsOptionalBindingsModule {
    @BindsOptionalOf
    abstract fun optionalPluginLyricsResolver(): PluginLyricsResolver
}
