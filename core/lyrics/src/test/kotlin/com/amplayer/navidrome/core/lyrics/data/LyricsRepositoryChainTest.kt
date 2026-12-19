package com.amplayer.navidrome.core.lyrics.data

import com.amplayer.navidrome.core.database.CachedLyricsRecord
import com.amplayer.navidrome.core.database.LyricsCacheRepository
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.lyrics.provider.AmllTtmlDbLyricsProvider
import com.amplayer.navidrome.core.lyrics.provider.LrcLibLyricsProvider
import com.amplayer.navidrome.core.lyrics.provider.EmbeddedTagLyricsProvider
import com.amplayer.navidrome.core.lyrics.provider.LyricsFetchOptions
import com.amplayer.navidrome.core.lyrics.provider.LyricsProvider
import com.amplayer.navidrome.core.lyrics.provider.OpenSubsonicLyricsProvider
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.VoiceAgent
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import com.amplayer.navidrome.core.subsonic.model.SubsonicLegacyLyrics
import com.amplayer.navidrome.core.subsonic.model.SubsonicLyricLine
import com.amplayer.navidrome.core.subsonic.model.SubsonicLyricWord
import com.amplayer.navidrome.core.subsonic.model.SubsonicStructuredLyrics
import com.amplayer.navidrome.core.subsonic.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LyricsRepositoryChainTest {

    private val serverId = ServerId("srv-main")
    private val testSong = Song(
        id = "song-42",
        serverId = serverId,
        title = "Midnight City",
        displayArtist = "M83",
        albumTitle = "Hurry Up",
        durationMs = 243_000L,
    )

    @Test
    fun cacheHitServesImmediatelyWithoutCallingProvidersAndPersistsOffset() = runTest {
        val cache = FakeLyricsCacheRepository()
        val prefs = FakeLyricsPreferencesRepository()
        val api = FakeSubsonicApiClient()

        val cachedTrack = LyricsTrack(
            songId = testSong.id,
            serverId = serverId,
            lines = persistentListOf(LyricLine(startTimeMs = 1_000L, endTimeMs = 4_000L, text = "Cached line")),
            source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
            isSynced = true,
        )
        cache.saveCachedLyrics(
            CachedLyricsRecord(
                serverId = serverId,
                songId = testSong.id,
                source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
                userOffsetMs = 300L,
                isSynced = true,
                payloadJson = LyricsTrackSerializer.encode(cachedTrack),
                cachedAtEpochMs = 1_000L,
            ),
        )

        val repository = DefaultLyricsRepository(
            cacheRepository = cache,
            preferencesRepository = prefs,
            providers = setOf(OpenSubsonicLyricsProvider(api)),
            clockMs = { 5_000L },
        )

        val initial = repository.observeLyrics(testSong).first { !it.isLoading }
        assertEquals(0, api.getLyricsBySongIdCalls)
        assertEquals(300L, initial.userOffsetMs)
        assertEquals(300L, initial.track?.offsetMs)
        assertEquals("Cached line", initial.track?.lines?.first()?.text)

        // Update offset beyond +2000ms -> clamped to +2000ms
        repository.updateUserOffsetMs(serverId, testSong.id, 3_500L)
        val updated = repository.observeLyrics(testSong).first { it.userOffsetMs == 2_000L }
        assertEquals(2_000L, updated.userOffsetMs)
        assertEquals(2_000L, updated.track?.offsetMs)
    }

    @Test
    fun openSubsonicStructuredV2WinsOverExternalProvidersAndMergesTranslation() = runTest {
        val cache = FakeLyricsCacheRepository()
        val prefs = FakeLyricsPreferencesRepository(
            LyricsPreferences(enableLrcLib = true, enableAmllTtmlDb = true),
        )
        val api = FakeSubsonicApiClient(
            structuredResult = persistentListOf(
                SubsonicStructuredLyrics(
                    lang = "en",
                    synced = true,
                    lines = persistentListOf(
                        SubsonicLyricLine(
                            value = "Waiting in a car",
                            startMs = 6_000L,
                            endMs = 9_000L,
                            agent = "v1",
                            words = persistentListOf(
                                SubsonicLyricWord("Waiting ", 6_000L, 7_000L),
                                SubsonicLyricWord("in ", 7_000L, 7_500L),
                                SubsonicLyricWord("a ", 7_500L, 8_000L),
                                SubsonicLyricWord("car", 8_000L, 9_000L),
                            ),
                        ),
                        SubsonicLyricLine(
                            value = "Waiting for a ride",
                            startMs = 16_000L,
                            endMs = 19_000L,
                            agent = "v2",
                        ),
                    ),
                ),
                SubsonicStructuredLyrics(
                    lang = "zh",
                    synced = true,
                    lines = persistentListOf(
                        SubsonicLyricLine(value = "在车里等待", startMs = 6_000L),
                        SubsonicLyricLine(value = "等待搭车", startMs = 16_000L),
                    ),
                ),
            ),
        )

        val lrcLibServer = MockWebServer()
        lrcLibServer.start()
        try {
            val repository = DefaultLyricsRepository(
                cacheRepository = cache,
                preferencesRepository = prefs,
                providers = setOf(
                    LrcLibLyricsProvider(OkHttpClient(), LyricsParserRegistry(), lrcLibServer.url("").toString().trimEnd('/')),
                    OpenSubsonicLyricsProvider(api),
                ),
                clockMs = { 9_000L },
            )

            val result = repository.observeLyrics(testSong).first { !it.isLoading && it.track != null }
            val track = result.track!!
            assertEquals(LyricsSource.OPEN_SUBSONIC_STRUCTURED, track.source)
            assertEquals(0, lrcLibServer.requestCount)
            assertTrue(track.isWordByWord)
            assertTrue(track.hasDuet)
            assertTrue(track.hasTranslation)
            // Intro interlude (0..6000) + line1 + gap interlude (9000..16000) + line2
            assertEquals(4, track.lines.size)
            assertTrue(track.lines[0].isInterlude)
            assertEquals("在车里等待", track.lines[1].translation)
            assertTrue(track.lines[2].isInterlude)
            assertEquals(VoiceAgent.SECONDARY, track.lines[3].voiceAgent)
        } finally {
            lrcLibServer.shutdown()
        }
    }

    @Test
    fun externalProvidersRespectFeatureTogglesAndFallbackCleanly() = runTest {
        val cache = FakeLyricsCacheRepository()
        val prefs = FakeLyricsPreferencesRepository(
            LyricsPreferences(enableLrcLib = false, enableAmllTtmlDb = false),
        )
        val api = FakeSubsonicApiClient()

        val lrcServer = MockWebServer()
        val amllServer = MockWebServer()
        lrcServer.start()
        amllServer.start()
        try {
            val sharedClient = SharedOkHttpClientFactory.create(TofuCertificateRegistry(), "2.7.13-test")
            val lrcProvider = LrcLibLyricsProvider(
                okHttpClient = sharedClient,
                baseUrl = lrcServer.url("").toString().trimEnd('/'),
            )
            val amllProvider = AmllTtmlDbLyricsProvider(
                okHttpClient = sharedClient,
                baseUrl = amllServer.url("").toString().trimEnd('/'),
            )
            val repository = DefaultLyricsRepository(
                cacheRepository = cache,
                preferencesRepository = prefs,
                providers = setOf(OpenSubsonicLyricsProvider(api), amllProvider, lrcProvider),
            )

            // Both toggles OFF -> returns null and makes 0 external HTTP calls
            assertNull(repository.refreshLyrics(testSong))
            assertEquals(0, lrcServer.requestCount)
            assertEquals(0, amllServer.requestCount)

            // Enable LRCLIB -> falls back to LRCLIB and caches result
            prefs.setEnableLrcLib(true)
            lrcServer.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "trackName": "Midnight City",
                      "artistName": "M83",
                      "instrumental": false,
                      "syncedLyrics": "[00:02.00]Waiting in a car\n[00:06.00]Waiting for a ride"
                    }
                    """.trimIndent(),
                ),
            )

            val fetched = repository.refreshLyrics(testSong)
            assertNotNull(fetched)
            assertEquals(LyricsSource.LRCLIB, fetched!!.source)
            assertEquals(2, fetched.lines.size)
            assertEquals(1, lrcServer.requestCount)
            assertExternalRequest(lrcServer, "/api/get")
            assertEquals(0, amllServer.requestCount)
            assertNotNull(cache.getCachedLyrics(serverId, testSong.id))

            // Enable AMLL TTML DB (priority 30 < LRCLIB priority 40) -> AMLL wins and preserves userOffsetMs
            repository.updateUserOffsetMs(serverId, testSong.id, -400L)
            prefs.setEnableAmllTtmlDb(true)
            amllServer.enqueue(
                MockResponse().setBody(
                    """{"rawLyricFile":"midnight.ttml","metadata":[["musicName",["Midnight City"]],["artists",["M83"]]]}""",
                ),
            )
            amllServer.enqueue(
                MockResponse().setBody(
                    """
                    <tt xmlns="http://www.w3.org/ns/ttml" xml:lang="en">
                      <body><div>
                        <p begin="00:01.000" end="00:04.000"><span begin="00:01.000" end="00:02.500">Wait</span><span begin="00:02.500" end="00:04.000">ing</span></p>
                      </div></body>
                    </tt>
                    """.trimIndent(),
                ),
            )

            val refreshed = repository.refreshLyrics(testSong)
            assertNotNull(refreshed)
            assertEquals(LyricsSource.AMLL_TTML_DB, refreshed!!.source)
            assertTrue(refreshed.isWordByWord)
            assertEquals(-400L, refreshed.offsetMs)
            assertEquals(2, amllServer.requestCount)
            assertExternalRequest(amllServer, "/metadata/raw-lyrics-index.jsonl")
            assertExternalRequest(amllServer, "/raw-lyrics/midnight.ttml")
        } finally {
            lrcServer.shutdown()
            amllServer.shutdown()
        }
    }

    private fun assertExternalRequest(server: MockWebServer, path: String) {
        val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        assertEquals("GET", request.method)
        assertEquals(path, request.requestUrl?.encodedPath)
        assertEquals("WeiloX/2.7.13-test (Android)", request.getHeader("User-Agent"))
        assertEquals("WeiloX", request.getHeader("X-Client"))
        assertNull(request.requestUrl?.queryParameter("c"))
    }

    @Test
    fun legacySubsonicFallbackWorksWhenStructuredLyricsEmpty() = runTest {
        val cache = FakeLyricsCacheRepository()
        val prefs = FakeLyricsPreferencesRepository()
        val api = FakeSubsonicApiClient(
            structuredResult = persistentListOf(),
            legacyResult = SubsonicLegacyLyrics(
                artist = "M83",
                title = "Midnight City",
                value = "Legacy plain line 1\nLegacy plain line 2",
            ),
        )
        val repository = DefaultLyricsRepository(
            cacheRepository = cache,
            preferencesRepository = prefs,
            providers = setOf(OpenSubsonicLyricsProvider(api)),
        )

        val fetched = repository.refreshLyrics(testSong)
        assertNotNull(fetched)
        assertEquals(LyricsSource.OPEN_SUBSONIC_LEGACY, fetched!!.source)
        assertEquals(2, fetched.lines.size)
    }

    @Test
    fun missingLyricsAndProviderFailuresHaveDifferentCooldowns() = runTest {
        var now = 0L
        val failedSong = testSong.copy(id = "failing")
        val provider = CountingProvider { song ->
            if (song.id == failedSong.id) throw IOException("temporary")
            null
        }
        val repo = DefaultLyricsRepository(FakeLyricsCacheRepository(), FakeLyricsPreferencesRepository(), setOf(provider), elapsedMs = { now })

        assertNull(repo.observeLyrics(testSong).first { !it.isLoading }.track)
        assertNull(repo.observeLyrics(failedSong).first { !it.isLoading }.track)
        now = 29_999L
        repo.observeLyrics(testSong).first { !it.isLoading }
        repo.observeLyrics(failedSong).first { !it.isLoading }
        assertEquals(listOf(testSong, failedSong), provider.calls)

        now = 30_000L
        repo.observeLyrics(testSong).first { !it.isLoading }
        repo.observeLyrics(failedSong).first { !it.isLoading }
        assertEquals(listOf(testSong, failedSong, failedSong), provider.calls)

        // A user retry bypasses the missing cooldown and starts a fresh one.
        repo.refreshLyrics(testSong)
        now = 329_999L
        repo.observeLyrics(testSong).first { !it.isLoading }
        assertEquals(listOf(testSong, failedSong, failedSong, testSong), provider.calls)
        now = 330_000L
        repo.observeLyrics(testSong).first { !it.isLoading }
        assertEquals(listOf(testSong, failedSong, failedSong, testSong, testSong), provider.calls)
    }

    @Test
    fun missingCooldownIsScopedToServerAndProviderToggles() = runTest {
        val otherServer = testSong.copy(serverId = ServerId("other"))
        val prefs = FakeLyricsPreferencesRepository()
        val provider = CountingProvider { null }
        val repo = DefaultLyricsRepository(FakeLyricsCacheRepository(), prefs, setOf(provider))
        repo.observeLyrics(testSong).first { !it.isLoading }
        repo.observeLyrics(otherServer).first { !it.isLoading }
        prefs.setEnableLrcLib(true)
        repo.observeLyrics(testSong).first { !it.isLoading }
        assertEquals(listOf(testSong, otherServer, testSong), provider.calls)
    }

    @Test
    fun cacheOnlySkipsProvidersAndOfflineObservationsAndRetriesUseOnlyEmbeddedLyrics() = runTest {
        val localSong = testSong.copy(id = "downloaded")
        val remote = CountingProvider { null }
        val reads = mutableListOf<Song>()
        val embedded = EmbeddedTagLyricsProvider(reader = { song ->
            reads += song
            if (song == localSong) "[00:02.00]Downloaded lyrics" else null
        })
        val prefs = FakeLyricsPreferencesRepository(LyricsPreferences(enableLrcLib = true, enableAmllTtmlDb = true))
        val repo = DefaultLyricsRepository(FakeLyricsCacheRepository(), prefs, setOf(remote, embedded))

        assertNull(repo.observeLyrics(localSong, LyricsLookupMode.CACHE_ONLY).first().track)
        assertEquals(emptyList<Song>(), reads)
        assertEquals(LyricsSource.EMBEDDED_TAG, repo.observeLyrics(localSong, LyricsLookupMode.LOCAL_ONLY).first { !it.isLoading }.track?.source)
        assertEquals(LyricsSource.EMBEDDED_TAG, repo.observeLyrics(localSong, LyricsLookupMode.CACHE_ONLY).first().track?.source)
        assertNull(repo.refreshLyrics(testSong, LyricsLookupMode.LOCAL_ONLY))
        assertEquals(listOf(localSong, testSong), reads)
        assertEquals(emptyList<Song>(), remote.calls)

        // An offline miss cannot suppress the first online lookup.
        repo.observeLyrics(testSong).first { !it.isLoading }
        assertEquals(listOf(testSong), remote.calls)
    }

    @Test
    fun automaticAndManualLookupShareFlightAndCancellationDoesNotCacheAMiss() = runTest {
        val release = CompletableDeferred<Unit>()
        var cancelled = 0
        val provider = CountingProvider {
            try {
                release.await()
                null
            } finally {
                if (!release.isCompleted) cancelled++
            }
        }
        val repo = DefaultLyricsRepository(FakeLyricsCacheRepository(), FakeLyricsPreferencesRepository(), setOf(provider))
        val first = async { repo.observeLyrics(testSong).first { !it.isLoading } }
        runCurrent()
        val retry = async { repo.refreshLyrics(testSong) }
        runCurrent()
        assertEquals(listOf(testSong), provider.calls)
        first.cancelAndJoin()
        assertEquals(0, cancelled)
        retry.cancelAndJoin()
        runCurrent()
        assertEquals(1, cancelled)

        release.complete(Unit)
        assertNull(repo.observeLyrics(testSong).first { !it.isLoading }.track)
        assertEquals(listOf(testSong, testSong), provider.calls)
    }

    @Test
    fun offsetEditedDuringRefreshIsPreservedWhenNewTrackIsSaved() = runTest {
        val release = CompletableDeferred<Unit>()
        val track = LyricsTrack(
            songId = testSong.id,
            serverId = serverId,
            lines = persistentListOf(LyricLine(startTimeMs = 1_000L, text = "Original")),
            source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
            isSynced = true,
        )
        var refreshing = false
        val provider = CountingProvider {
            if (refreshing) {
                release.await()
                track.copy(lines = persistentListOf(LyricLine(startTimeMs = 1_000L, text = "Updated")))
            } else {
                track
            }
        }
        val repo = DefaultLyricsRepository(FakeLyricsCacheRepository(), FakeLyricsPreferencesRepository(), setOf(provider))
        repo.refreshLyrics(testSong)
        refreshing = true
        val inFlight = async { repo.refreshLyrics(testSong) }
        runCurrent()
        assertEquals(2, provider.calls.size)
        repo.updateUserOffsetMs(serverId, testSong.id, 700L)
        release.complete(Unit)
        assertEquals(700L, inFlight.await()?.offsetMs)
        val cached = repo.observeLyrics(testSong).first { !it.isLoading }
        assertEquals(700L, cached.userOffsetMs)
        assertEquals("Updated", cached.track?.lines?.single()?.text)
    }

    @Test
    fun structuredCancellationNeverFallsBackToLegacyOrOtherProviders() = runTest {
        val api = FakeSubsonicApiClient(onStructured = { awaitCancellation() })
        val other = CountingProvider(priority = 99) { null }
        val repo = DefaultLyricsRepository(FakeLyricsCacheRepository(), FakeLyricsPreferencesRepository(), setOf(OpenSubsonicLyricsProvider(api), other))
        val pending = async { repo.observeLyrics(testSong).first { !it.isLoading } }
        runCurrent()
        assertEquals(1, api.getLyricsBySongIdCalls)
        pending.cancelAndJoin()
        runCurrent()
        assertEquals(0, api.getLyricsCalls)
        assertEquals(emptyList<Song>(), other.calls)
    }

    @Test
    fun transientStructuredFailureSkipsLegacyFallbackAndUsesErrorCooldown() = runTest {
        var now = 0L
        val api = FakeSubsonicApiClient(onStructured = { throw IOException("unavailable") })
        val repo = DefaultLyricsRepository(FakeLyricsCacheRepository(), FakeLyricsPreferencesRepository(), setOf(OpenSubsonicLyricsProvider(api)), elapsedMs = { now })
        repo.observeLyrics(testSong).first { !it.isLoading }
        assertEquals(1, api.getLyricsBySongIdCalls)
        assertEquals(0, api.getLyricsCalls)
        now = 29_999L
        repo.observeLyrics(testSong).first { !it.isLoading }
        assertEquals(1, api.getLyricsBySongIdCalls)
        now = 30_000L
        repo.observeLyrics(testSong).first { !it.isLoading }
        assertEquals(2, api.getLyricsBySongIdCalls)
        assertEquals(0, api.getLyricsCalls)
    }

    @Test
    fun unsupportedStructuredEndpointFallsBackToLegacyLyrics() = runTest {
        val api = FakeSubsonicApiClient(
            onStructured = {
                throw SubsonicApiException(
                    code = SubsonicApiException.ERROR_INCOMPATIBLE_SERVER_PROTOCOL,
                    message = "Structured lyrics unsupported",
                )
            },
            legacyResult = SubsonicLegacyLyrics(
                artist = "M83",
                title = "Midnight City",
                value = "Legacy fallback line",
            ),
        )
        val repo = DefaultLyricsRepository(FakeLyricsCacheRepository(), FakeLyricsPreferencesRepository(), setOf(OpenSubsonicLyricsProvider(api)))
        val fetched = repo.refreshLyrics(testSong)
        assertNotNull(fetched)
        assertEquals(LyricsSource.OPEN_SUBSONIC_LEGACY, fetched!!.source)
        assertEquals(1, api.getLyricsBySongIdCalls)
        assertEquals(1, api.getLyricsCalls)
    }

    @Test
    fun openSubsonicLyricsProviderSkipsLocalFolderSongs() = runTest {
        val api = FakeSubsonicApiClient(
            legacyResult = SubsonicLegacyLyrics(
                artist = "M83",
                title = "Midnight City",
                value = "Should never be returned",
            ),
        )
        val provider = OpenSubsonicLyricsProvider(api)
        val localSong = testSong.copy(serverId = ServerId("${ServerId.LOCAL_PREFIX}music"))

        assertNull(provider.fetch(localSong, LyricsFetchOptions()))
        assertEquals(0, api.getLyricsBySongIdCalls)
    }

    @Test
    fun adjustUserOffsetMsOnMissingRowCreatesPlaceholderPreservedBySubsequentFetch() = runTest {
        val cache = FakeLyricsCacheRepository()
        val fetchedTrack = LyricsTrack(
            songId = testSong.id,
            serverId = serverId,
            lines = persistentListOf(LyricLine(startTimeMs = 1_000L, text = "Fetched line")),
            source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
            isSynced = true,
        )
        val provider = CountingProvider { fetchedTrack }
        val repo = DefaultLyricsRepository(cache, FakeLyricsPreferencesRepository(), setOf(provider))

        repo.adjustUserOffsetMs(serverId, testSong.id, 100L)
        repo.adjustUserOffsetMs(serverId, testSong.id, 100L)

        val placeholder = cache.getCachedLyrics(serverId, testSong.id)
        assertNotNull(placeholder)
        assertEquals(0, placeholder?.formatVersion)
        assertEquals(200L, placeholder?.userOffsetMs)

        // Placeholder row decodes to track=null, so online lookup still runs and preserves +200ms.
        val cacheOnly = repo.observeLyrics(testSong, LyricsLookupMode.CACHE_ONLY).first()
        assertNull(cacheOnly.track)
        assertEquals(200L, cacheOnly.userOffsetMs)

        val loaded = repo.observeLyrics(testSong).first { !it.isLoading && it.track != null }
        assertEquals(1, provider.calls.size)
        assertEquals(200L, loaded.userOffsetMs)
        assertEquals(200L, loaded.track?.offsetMs)
        assertEquals(CachedLyricsRecord.CURRENT_FORMAT_VERSION, cache.getCachedLyrics(serverId, testSong.id)?.formatVersion)
    }

    @Test
    fun resetOffsetOnMissingRowDoesNotCreatePlaceholder() = runTest {
        val cache = FakeLyricsCacheRepository()
        val repo = DefaultLyricsRepository(cache, FakeLyricsPreferencesRepository(), emptySet())

        repo.updateUserOffsetMs(serverId, testSong.id, 0L)
        assertNull(cache.getCachedLyrics(serverId, testSong.id))
    }

    @Test
    fun concurrentSaveTrackAndAdjustUserOffsetSerializeUnderCacheWrites() = runTest {
        val saveStarted = CompletableDeferred<Unit>()
        val allowSaveFinish = CompletableDeferred<Unit>()
        var blockNextSave = true
        val cache = FakeLyricsCacheRepository(
            onSave = {
                if (blockNextSave) {
                    blockNextSave = false
                    saveStarted.complete(Unit)
                    allowSaveFinish.await()
                }
            },
        )
        val track = LyricsTrack(
            songId = testSong.id,
            serverId = serverId,
            lines = persistentListOf(LyricLine(startTimeMs = 1_000L, text = "Synced")),
            source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
            isSynced = true,
        )
        val provider = CountingProvider { track }
        val repo = DefaultLyricsRepository(cache, FakeLyricsPreferencesRepository(), setOf(provider))

        val refresh = async { repo.refreshLyrics(testSong) }
        saveStarted.await()

        // While saveTrack holds cacheWrites, queue an incremental adjustment.
        val adjust = async { repo.adjustUserOffsetMs(serverId, testSong.id, 150L) }
        runCurrent()
        assertEquals(false, adjust.isCompleted)

        allowSaveFinish.complete(Unit)
        refresh.await()
        adjust.await()

        val finalState = repo.observeLyrics(testSong, LyricsLookupMode.CACHE_ONLY).first()
        assertEquals(150L, finalState.userOffsetMs)
        assertEquals(150L, finalState.track?.offsetMs)
    }
}

private class FakeLyricsCacheRepository(
    private val onSave: (suspend () -> Unit)? = null,
) : LyricsCacheRepository {
    private val store = MutableStateFlow<Map<Pair<ServerId, String>, CachedLyricsRecord>>(emptyMap())

    override fun observeCachedLyrics(serverId: ServerId, songId: String): Flow<CachedLyricsRecord?> =
        store.map { it[serverId to songId] }

    override suspend fun getCachedLyrics(serverId: ServerId, songId: String): CachedLyricsRecord? =
        store.value[serverId to songId]

    override suspend fun saveCachedLyrics(record: CachedLyricsRecord) {
        onSave?.invoke()
        store.value = store.value + ((record.serverId to record.songId) to record)
    }

    override suspend fun updateUserOffsetMs(serverId: ServerId, songId: String, userOffsetMs: Long) {
        val clamped = CachedLyricsRecord.clampUserOffsetMs(userOffsetMs)
        val current = store.value[serverId to songId]
        if (current != null) {
            store.value = store.value + ((serverId to songId) to current.copy(userOffsetMs = clamped))
        } else if (clamped != 0L) {
            store.value = store.value + ((serverId to songId) to placeholderRecord(serverId, songId, clamped))
        }
    }

    override suspend fun adjustUserOffsetMs(serverId: ServerId, songId: String, deltaMs: Long): Long {
        val current = store.value[serverId to songId]
        val base = CachedLyricsRecord.clampUserOffsetMs(current?.userOffsetMs ?: 0L)
        val boundedDelta = deltaMs.coerceIn(
            CachedLyricsRecord.MIN_USER_OFFSET_MS * 2L,
            CachedLyricsRecord.MAX_USER_OFFSET_MS * 2L,
        )
        val clamped = CachedLyricsRecord.clampUserOffsetMs(base + boundedDelta)
        if (current != null) {
            store.value = store.value + ((serverId to songId) to current.copy(userOffsetMs = clamped))
        } else if (clamped != 0L) {
            store.value = store.value + ((serverId to songId) to placeholderRecord(serverId, songId, clamped))
        }
        return clamped
    }

    override suspend fun deleteCachedLyrics(serverId: ServerId, songId: String) {
        store.value = store.value - (serverId to songId)
    }

    private fun placeholderRecord(serverId: ServerId, songId: String, offsetMs: Long) = CachedLyricsRecord(
        serverId = serverId,
        songId = songId,
        source = LyricsSource.LOCAL_CACHE,
        userOffsetMs = offsetMs,
        formatVersion = 0,
        payloadJson = "",
        cachedAtEpochMs = 0L,
    )
}

private class FakeLyricsPreferencesRepository(
    initial: LyricsPreferences = LyricsPreferences(),
) : LyricsPreferencesRepository {
    private val state = MutableStateFlow(initial)
    override val preferences: Flow<LyricsPreferences> = state
    override suspend fun currentPreferences(): LyricsPreferences = state.value
    override suspend fun setEnableLrcLib(enabled: Boolean) { state.value = state.value.copy(enableLrcLib = enabled) }
    override suspend fun setEnableAmllTtmlDb(enabled: Boolean) { state.value = state.value.copy(enableAmllTtmlDb = enabled) }
    override suspend fun setShowTranslation(show: Boolean) { state.value = state.value.copy(showTranslation = show) }
    override suspend fun setShowRomanization(show: Boolean) { state.value = state.value.copy(showRomanization = show) }
    override suspend fun setInactiveLineBlurEnabled(enabled: Boolean) { state.value = state.value.copy(inactiveLineBlurEnabled = enabled) }
    override suspend fun setKeepScreenOn(enabled: Boolean) { state.value = state.value.copy(keepScreenOn = enabled) }
}

private class CountingProvider(
    override val priority: Int = 10,
    val fetchResult: suspend (Song) -> LyricsTrack?,
) : LyricsProvider {
    override val source = LyricsSource.OPEN_SUBSONIC_STRUCTURED
    val calls = mutableListOf<Song>()

    override suspend fun fetch(song: Song, options: LyricsFetchOptions): LyricsTrack? {
        calls += song
        return fetchResult(song)
    }
}

private class FakeSubsonicApiClient(
    private val structuredResult: ImmutableList<SubsonicStructuredLyrics> = persistentListOf(),
    private val legacyResult: SubsonicLegacyLyrics? = null,
    private val onStructured: suspend () -> Unit = {},
) : SubsonicApiClient {
    var getLyricsBySongIdCalls: Int = 0
    var getLyricsCalls: Int = 0

    override suspend fun getLyricsBySongId(
        serverId: ServerId,
        songId: String,
    ): ImmutableList<SubsonicStructuredLyrics> {
        getLyricsBySongIdCalls++
        onStructured()
        return structuredResult
    }

    override suspend fun getLyrics(
        serverId: ServerId,
        artist: String?,
        title: String?,
    ): SubsonicLegacyLyrics? {
        getLyricsCalls++
        return legacyResult
    }

    override suspend fun getOpenSubsonicExtensions(
        baseUrl: String,
        fallbackUrl: String?,
        allowInsecureHttp: Boolean,
        pinnedCertSha256: String?,
    ): OpenSubsonicCapabilities = error("unused")

    override suspend fun ping(server: ServerConfig, secret: String): PingResult = error("unused")
    override suspend fun ping(serverId: ServerId): PingResult = error("unused")
    override suspend fun getAlbumList2(serverId: ServerId, type: AlbumListType, size: Int, offset: Int, genre: String?, musicFolderId: String?, fromYear: Int?, toYear: Int?): ImmutableList<Album> = error("unused")
    override suspend fun getAlbum(serverId: ServerId, albumId: String): AlbumWithSongs = error("unused")
    override suspend fun getArtists(serverId: ServerId, musicFolderId: String?): ImmutableList<Artist> = error("unused")
    override suspend fun getArtist(serverId: ServerId, artistId: String): ArtistWithAlbums = error("unused")
    override suspend fun getPlaylists(serverId: ServerId, username: String?): ImmutableList<Playlist> = error("unused")
    override suspend fun getPlaylist(serverId: ServerId, playlistId: String): PlaylistWithSongs = error("unused")
    override suspend fun getGenres(serverId: ServerId): ImmutableList<Genre> = error("unused")
    override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?): StarredItems = error("unused")
    override suspend fun getMusicFolders(serverId: ServerId): ImmutableList<MusicFolder> = error("unused")
    override suspend fun getIndexes(serverId: ServerId, musicFolderId: String?, ifModifiedSince: Long?): IndexesResult = error("unused")
    override suspend fun search3(serverId: ServerId, query: String, artistCount: Int, artistOffset: Int, albumCount: Int, albumOffset: Int, songCount: Int, songOffset: Int, musicFolderId: String?): SearchResults = error("unused")
    override suspend fun getSimilarSongs2(serverId: ServerId, songId: String, count: Int): ImmutableList<Song> = error("unused")
    override suspend fun getRandomSongs(serverId: ServerId, size: Int, genre: String?, musicFolderId: String?): ImmutableList<Song> = error("unused")
    override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = error("unused")
    override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = error("unused")
}
