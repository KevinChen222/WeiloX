package com.amplayer.navidrome.lyrics

import com.amplayer.navidrome.core.lyrics.data.LyricsLookupMode
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.lyrics.data.LyricsRepository
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.lyrics.ExternalLyricsSnapshot
import com.amplayer.navidrome.core.playback.lyrics.ExternalLyricsSource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Application-scoped [ExternalLyricsSource] bridging `:core:lyrics` into `:core:playback` via Hilt
 * without introducing a module dependency between them.
 */
@Singleton
class AppExternalLyricsSource @Inject constructor(
    private val lyricsRepository: LyricsRepository,
    private val lyricsPreferencesRepository: LyricsPreferencesRepository,
) : ExternalLyricsSource {

    override fun observeLyrics(song: Song, allowOnline: Boolean): Flow<ExternalLyricsSnapshot> {
        val mode = if (allowOnline) LyricsLookupMode.ONLINE else LyricsLookupMode.LOCAL_ONLY
        val showTranslationFlow = lyricsPreferencesRepository.preferences
            .map { it.showTranslation }
            .distinctUntilChanged()
        return combine(
            lyricsRepository.observeLyrics(song, mode),
            showTranslationFlow,
        ) { loadResult, showTranslation ->
            ExternalLyricsSnapshot(
                track = loadResult.track,
                userOffsetMs = loadResult.userOffsetMs,
                showTranslation = showTranslation,
            )
        }.distinctUntilChanged()
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ExternalLyricsModule {
    @Binds
    @Singleton
    abstract fun bindExternalLyricsSource(impl: AppExternalLyricsSource): ExternalLyricsSource
}
