package com.amplayer.navidrome.core.lyrics.provider

import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * Per-request options supplied to every [LyricsProvider] in the priority chain.
 */
data class LyricsFetchOptions(
    val enableLrcLib: Boolean = false,
    val enableAmllTtmlDb: Boolean = false,
    val preferredLanguages: ImmutableList<String> = persistentListOf(),
)

/**
 * Pluggable lyrics data-source provider registered via Hilt `@IntoSet` multibinding.
 *
 * Adding a new external or local lyrics source only requires implementing this interface and
 * binding it `@IntoSet` without modifying [com.amplayer.navidrome.core.lyrics.data.LyricsRepository].
 */
interface LyricsProvider {
    /** Lookup order: lower values execute earlier in the chain. */
    val priority: Int

    /** Provenance tag attached to tracks produced by this provider. */
    val source: LyricsSource

    /** Local providers opt out so offline lookups cannot accidentally reach a remote source. */
    val requiresNetwork: Boolean get() = true

    /** Returns `null` for absent or disabled lyrics. Failures should propagate for retry backoff. */
    suspend fun fetch(
        song: Song,
        options: LyricsFetchOptions,
    ): LyricsTrack?
}
