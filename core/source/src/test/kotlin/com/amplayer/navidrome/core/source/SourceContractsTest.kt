package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceContractsTest {

    @Test
    fun audioQualityTierWireKeyAndMusicFreeAliasesRoundTrip() {
        for (tier in AudioQualityTier.entries) {
            assertEquals(tier, AudioQualityTier.fromWireKey(tier.wireKey))
            assertEquals(tier, AudioQualityTier.fromWireKey(tier.name))
        }
        assertEquals(AudioQualityTier.LOSSLESS, AudioQualityTier.fromWireKey("super"))
        assertEquals(AudioQualityTier.LOSSLESS, AudioQualityTier.fromWireKey("flac"))
        assertEquals(AudioQualityTier.HI_RES, AudioQualityTier.fromWireKey("flac24bit"))
        assertEquals(AudioQualityTier.HI_RES, AudioQualityTier.fromWireKey("hi-res"))
        assertEquals(AudioQualityTier.HIGH, AudioQualityTier.fromWireKey("320k"))
        assertEquals(AudioQualityTier.STANDARD, AudioQualityTier.fromMusicFreeKey("unknown-tier"))
        assertNull(AudioQualityTier.fromWireKey("   "))
    }

    @Test
    fun resolvedStreamMediaEnforcesCachePolicyPreviewAndExpirySafetyWindow() {
        val cacheable = ResolvedStreamMedia(
            uri = "https://cdn.example.invalid/stream.flac",
            headers = mapOf("Referer" to "https://example.invalid/"),
            expiresAtMs = 100_000L,
            actualQuality = AudioQualityTier.LOSSLESS,
            isPreview = false,
            cachePolicy = StreamCachePolicy.ALLOW,
            mimeType = "audio/flac",
        )
        assertTrue(cacheable.allowUrlCache)
        assertTrue(cacheable.allowAudioByteCache)
        assertTrue(cacheable.allowDiskCache)
        assertEquals(StreamCachePolicy.ALLOW, cacheable.audioByteCachePolicy)
        assertFalse(cacheable.isExpiredAt(nowEpochMs = 89_999L, safetyWindowMs = 10_000L))
        assertTrue(cacheable.isExpiredAt(nowEpochMs = 90_000L, safetyWindowMs = 10_000L))

        // Preview clips must bypass both URL reuse and SimpleCache audio byte caching.
        val preview = cacheable.copy(isPreview = true)
        assertFalse(preview.allowUrlCache)
        assertFalse(preview.allowAudioByteCache)
        assertFalse(preview.allowDiskCache)

        // Ephemeral URL NO_STORE is decoupled from audio byte SimpleCache ALLOW.
        val ephemeralUrlOnly = cacheable.copy(
            cachePolicy = StreamCachePolicy.NO_STORE,
            audioByteCachePolicy = StreamCachePolicy.ALLOW,
        )
        assertFalse(ephemeralUrlOnly.allowUrlCache)
        assertTrue(ephemeralUrlOnly.allowAudioByteCache)
        assertTrue(ephemeralUrlOnly.allowDiskCache)

        // Explicit audioByteCachePolicy = NO_STORE strictly disables SimpleCache even if URL cache is ALLOW.
        val noByteStore = cacheable.copy(
            cachePolicy = StreamCachePolicy.ALLOW,
            audioByteCachePolicy = StreamCachePolicy.NO_STORE,
        )
        assertTrue(noByteStore.allowUrlCache)
        assertFalse(noByteStore.allowAudioByteCache)
        assertFalse(noByteStore.allowDiskCache)

        // Wire key parsing
        assertEquals(StreamCachePolicy.ALLOW, StreamCachePolicy.fromWireKey("allow"))
        assertEquals(StreamCachePolicy.ALLOW, StreamCachePolicy.fromWireKey("  ALLOW "))
        assertEquals(StreamCachePolicy.NO_STORE, StreamCachePolicy.fromWireKey("no-store"))
        assertEquals(StreamCachePolicy.NO_STORE, StreamCachePolicy.fromWireKey("no_store"))
        assertNull(StreamCachePolicy.fromWireKey("   "))
        assertNull(StreamCachePolicy.fromWireKey("unknown-directive"))

        val neverExpiring = cacheable.copy(expiresAtMs = null)
        assertFalse(neverExpiring.isExpiredAt(nowEpochMs = Long.MAX_VALUE / 2))

        assertThrows(IllegalArgumentException::class.java) {
            ResolvedStreamMedia(uri = "   ")
        }
    }

    @Test
    fun sourceCapabilitiesDefaultsReflectBackendConstraints() {
        assertEquals(PlaybackBackendMode.MEDIA3_URL, SourceCapabilities.SUBSONIC_DEFAULT.playbackBackendMode)
        assertTrue(SourceCapabilities.SUBSONIC_DEFAULT.supportsFullCatalogSync)
        assertTrue(SourceCapabilities.SUBSONIC_DEFAULT.supportsStreamCache)

        assertFalse(SourceCapabilities.PLUGIN_DEFAULT.supportsFullCatalogSync)
        assertFalse(SourceCapabilities.PLUGIN_DEFAULT.supportsStreamCache)
        assertTrue(SourceCapabilities.PLUGIN_DEFAULT.supportsDsp)

        val drm = SourceCapabilities.DELEGATED_DRM_DEFAULT
        assertTrue(drm.isDelegatedDrm)
        assertFalse(drm.supportsDownload)
        assertFalse(drm.supportsStreamCache)
        assertFalse(drm.supportsPreload)
        assertFalse(drm.supportsDsp)
        assertFalse(drm.supportsBitPerfectOutput)
        assertFalse(drm.supportsCrossfade)
    }

    @Test
    fun sourceRegistryCapabilitiesForHandlesSubsonicLocalAndPluginIds() {
        val pluginServerId = ServerId.forPlugin("demo")
        val customCaps = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsHomeFeed = true,
            supportsLyrics = true,
        )
        val fakeSource = object : MusicSource {
            override val serverId: ServerId = pluginServerId
            override val displayName: String = "Demo"
            override val capabilities: SourceCapabilities = customCaps
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia? = null
        }
        val registry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> =
                MutableStateFlow(persistentListOf(fakeSource))

            override fun getSource(serverId: ServerId): MusicSource? =
                if (serverId == pluginServerId) fakeSource else null

            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }

        assertEquals(SourceCapabilities.SUBSONIC_DEFAULT, registry.capabilitiesFor(ServerId("nas-1")))
        assertEquals(SourceCapabilities.LOCAL_FOLDER_DEFAULT, registry.capabilitiesFor(ServerId("local:main")))
        assertEquals(customCaps, registry.capabilitiesFor(pluginServerId))
        assertNull(registry.capabilitiesFor(ServerId.forPlugin("unregistered")))
    }

    @Test
    fun pluginAuthSpecAndSearchTypeAndBackupEntryContracts() {
        val authSpec = PluginAuthSpec(
            userVariables = persistentListOf(
                PluginUserVariableSpec(key = "token", name = "Token", hint = "Optional", secret = true),
            ),
            webAuth = PluginWebAuthSpec(
                loginUrl = "https://auth.example.invalid/login",
                cookieDomains = persistentListOf("example.invalid"),
                requiredCookies = persistentListOf("SESSION"),
                captureCookies = persistentListOf("SESSION", "CSRF"),
                targetCookieVariable = "cookie",
            ),
            qrAuth = PluginQrAuthSpec(pollIntervalMs = 2_000L),
            supportsAuthStatus = true,
            supportsLogout = true,
        )
        assertTrue(authSpec.hasAnyAuthMethod)
        assertTrue(authSpec.hasUserVariables)
        assertTrue(authSpec.hasWebAuth)
        assertTrue(authSpec.hasQrAuth)
        assertFalse(PluginAuthSpec().hasAnyAuthMethod)

        assertThrows(IllegalArgumentException::class.java) {
            PluginQrAuthSpec(pollIntervalMs = 100L)
        }

        assertEquals(PluginSearchType.SONG, PluginSearchType.fromMusicFreeKey("music"))
        assertEquals(PluginSearchType.PLAYLIST, PluginSearchType.fromMusicFreeKey("sheet"))
        assertEquals(PluginSearchType.ALBUM, PluginSearchType.fromMusicFreeKey("album"))
        assertEquals(PluginSearchType.ARTIST, PluginSearchType.fromMusicFreeKey("artist"))

        val entry = PluginBackupEntry(
            pluginId = "demo-source",
            name = "Demo Source",
            srcUrl = "https://plugins.example.invalid/demo.js",
            version = "1.0.0",
            enabled = true,
            attachedEnhancerId = "demo-enhancer",
            kind = PluginKind.PRIMARY,
        )
        val encoded = Json.encodeToString(entry)
        assertEquals(entry, Json.decodeFromString<PluginBackupEntry>(encoded))

        val serverId = ServerId.forPlugin("demo")
        val album = Album(id = "a1", serverId = serverId, title = "Album", displayArtist = "Artist")
        val playlist = Playlist(id = "p1", serverId = serverId, name = "Playlist")
        val feed = PluginHomeShelfFeed(
            heroItems = persistentListOf(PluginShelfItem.PlaylistItem(playlist, eyebrow = "FEATURED")),
            sections = persistentListOf(
                PluginHomeShelfSection(
                    id = "sec-1",
                    title = "Charts",
                    items = persistentListOf(PluginShelfItem.AlbumItem(album)),
                ),
            ),
        )
        assertFalse(feed.isEmpty)
        assertTrue(PluginHomeShelfFeed().isEmpty)
    }

    @Test
    fun pluginRequestPolicyDefaultsClampingSerializationAndCapabilityMerge() {
        val defaultPolicy = PluginRequestPolicy.DEFAULT
        assertEquals(3, defaultPolicy.maxConcurrentRequests)
        assertEquals(0L, defaultPolicy.minRequestIntervalMs)
        assertTrue(defaultPolicy.respectRetryAfter)
        assertNull(defaultPolicy.allowPreload)
        assertNull(defaultPolicy.allowDownload)
        assertFalse(defaultPolicy.isCustom)

        // Clamping helpers enforce 1..8 concurrency and 0..5000ms pacing bounds
        assertEquals(1, PluginRequestPolicy.clampMaxConcurrentRequests(0))
        assertEquals(1, PluginRequestPolicy.clampMaxConcurrentRequests(-5))
        assertEquals(8, PluginRequestPolicy.clampMaxConcurrentRequests(64))
        assertEquals(0L, PluginRequestPolicy.clampMinRequestIntervalMs(-100L))
        assertEquals(5_000L, PluginRequestPolicy.clampMinRequestIntervalMs(30_000L))

        val clampedLow = PluginRequestPolicy.createClamped(
            maxConcurrentRequests = 0,
            minRequestIntervalMs = -10L,
            respectRetryAfter = false,
            allowPreload = false,
            allowDownload = false,
        )
        assertEquals(1, clampedLow.maxConcurrentRequests)
        assertEquals(0L, clampedLow.minRequestIntervalMs)
        assertFalse(clampedLow.respectRetryAfter)
        assertEquals(false, clampedLow.allowPreload)
        assertEquals(false, clampedLow.allowDownload)
        assertTrue(clampedLow.isCustom)

        val rawOutOfBounds = PluginRequestPolicy(
            maxConcurrentRequests = 99,
            minRequestIntervalMs = 99_999L,
            respectRetryAfter = true,
            allowPreload = false,
            allowDownload = null,
        )
        assertEquals(8, rawOutOfBounds.effectiveMaxConcurrentRequests)
        assertEquals(5_000L, rawOutOfBounds.effectiveMinRequestIntervalMs)
        val normalized = rawOutOfBounds.normalized()
        assertEquals(8, normalized.maxConcurrentRequests)
        assertEquals(5_000L, normalized.minRequestIntervalMs)

        // Serialization round-trip
        val encoded = Json.encodeToString(clampedLow)
        assertEquals(clampedLow, Json.decodeFromString<PluginRequestPolicy>(encoded))

        // Capability merge respects non-null overrides and preserves untouched flags
        val baseCaps = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsPreload = true,
            supportsDownload = true,
        )
        val merged = rawOutOfBounds.applyTo(baseCaps)
        assertFalse(merged.supportsPreload)
        assertTrue(merged.supportsDownload)

        // InstalledPlugin and PluginPreviewInfo default cleanly to PluginRequestPolicy.DEFAULT
        val serverId = ServerId.forPlugin("demo-source")
        val installed = InstalledPlugin(pluginId = "demo-source", serverId = serverId, name = "Demo")
        assertEquals(PluginRequestPolicy.DEFAULT, installed.requestPolicy)
        val preview = PluginPreviewInfo(
            pluginId = "demo-source",
            name = "Demo",
            sourceCode = "module.exports = {};",
            sha256Digest = "deadbeef",
        )
        assertEquals(PluginRequestPolicy.DEFAULT, preview.requestPolicy)
    }

    @Test
    fun v2030AccountLibraryDailyRecoMutationsAndQualityContracts() = runBlocking {
        // All 14 new capability flags default to false for backward compatibility
        val defaultCaps = SourceCapabilities()
        assertFalse(defaultCaps.supportsUserPlaylists)
        assertFalse(defaultCaps.supportsUserLikedSongs)
        assertFalse(defaultCaps.supportsUserSavedAlbums)
        assertFalse(defaultCaps.supportsUserFollowedArtists)
        assertFalse(defaultCaps.supportsUserRecentSongs)
        assertFalse(defaultCaps.supportsDailyRecommendSongs)
        assertFalse(defaultCaps.supportsDailyRecommendPlaylists)
        assertFalse(defaultCaps.supportsPersonalFm)
        assertFalse(defaultCaps.supportsSongLikeMutation)
        assertFalse(defaultCaps.supportsCollectionSaveMutation)
        assertFalse(defaultCaps.supportsPlaylistCreate)
        assertFalse(defaultCaps.supportsPlaylistEditTracks)
        assertFalse(defaultCaps.supportsPlaylistDelete)
        assertFalse(defaultCaps.supportsQualityCatalog)
        assertFalse(defaultCaps.supportsAnyUserLibrary)
        assertFalse(defaultCaps.supportsAnyDailyRecommend)

        assertTrue(defaultCaps.copy(supportsUserPlaylists = true).supportsAnyUserLibrary)
        assertTrue(defaultCaps.copy(supportsDailyRecommendSongs = true).supportsAnyDailyRecommend)
        assertTrue(defaultCaps.copy(supportsDailyRecommendPlaylists = true).supportsAnyDailyRecommend)

        // AudioQualityTier ceiling order and display subtitles
        assertEquals(
            listOf(
                AudioQualityTier.HI_RES,
                AudioQualityTier.LOSSLESS,
                AudioQualityTier.HIGH,
                AudioQualityTier.STANDARD,
                AudioQualityTier.LOW,
            ),
            AudioQualityTier.CEILING_ORDER,
        )
        for (tier in AudioQualityTier.entries) {
            assertTrue(tier.displaySubtitle.isNotBlank())
        }

        // Optional telemetry fields on ResolvedStreamMedia
        val telemetryStream = ResolvedStreamMedia(
            uri = "https://cdn.example.invalid/hires.flac",
            actualQuality = AudioQualityTier.HI_RES,
            bitrateBps = 2_822_400,
            sampleRateHz = 96_000,
            bitDepth = 24,
        )
        assertEquals(2_822_400, telemetryStream.bitrateBps)
        assertEquals(96_000, telemetryStream.sampleRateHz)
        assertEquals(24, telemetryStream.bitDepth)

        // New data models and validations
        val serverId = ServerId.forPlugin("demo-account")
        val song = Song(id = "s1", serverId = serverId, title = "Track", displayArtist = "Artist")
        val playlist = Playlist(id = "p1", serverId = serverId, name = "Created")
        val userPlaylists = PluginUserPlaylistsPage(
            likedPlaylist = Playlist(id = "p-liked", serverId = serverId, name = "Liked"),
            created = persistentListOf(playlist),
            subscribed = persistentListOf(),
            page = 1,
            isEnd = true,
        )
        assertFalse(userPlaylists.isEmpty)
        assertTrue(PluginUserPlaylistsPage().isEmpty)
        assertThrows(IllegalArgumentException::class.java) {
            PluginUserPlaylistsPage(page = 0)
        }

        val daily = PluginDailyRecommendSongs(
            songs = persistentListOf(song),
            title = "Daily",
            subtitle = "Fresh picks",
            dateLabel = "2026-12-11",
            reasonBySongId = persistentMapOf("s1" to "Similar taste"),
        )
        assertFalse(daily.isEmpty)
        assertEquals("Similar taste", daily.reasonBySongId["s1"])

        assertEquals(PluginCollectionType.PLAYLIST, PluginCollectionType.fromWireKey("sheet"))
        assertEquals(PluginCollectionType.ALBUM, PluginCollectionType.fromWireKey("album"))
        assertEquals(PluginCollectionType.ARTIST, PluginCollectionType.fromWireKey("artist"))
        assertEquals(PluginPlaylistGroup.entries.size, 3)

        val saveResult = PluginCollectionSaveResult(saved = true, message = "Saved")
        assertTrue(saveResult.saved)

        val createReq = PluginPlaylistCreateRequest(title = "My List", description = "Desc", isPrivate = true)
        assertEquals("My List", createReq.title)
        assertThrows(IllegalArgumentException::class.java) {
            PluginPlaylistCreateRequest(title = "   ")
        }

        // Typed error codes and exception
        assertEquals(PluginErrorCode.AUTH_REQUIRED, PluginErrorCode.fromWireKey("auth_required"))
        assertEquals(PluginErrorCode.AUTH_EXPIRED, PluginErrorCode.fromWireKey("auth-expired"))
        assertEquals(PluginErrorCode.RATE_LIMITED, PluginErrorCode.fromWireKey("RATE_LIMITED"))
        val ex = PluginSourceException(PluginErrorCode.AUTH_EXPIRED, "Session expired")
        assertEquals(PluginErrorCode.AUTH_EXPIRED, ex.code)
        assertEquals("Session expired", ex.message)

        // Default MusicSource & SourceRegistry methods fail cleanly / return empty without overriding
        val minimalSource = object : MusicSource {
            override val serverId: ServerId = serverId
            override val displayName: String = "Minimal"
            override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT
            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia? = null
        }
        val registry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> =
                MutableStateFlow(persistentListOf(minimalSource))

            override fun getSource(serverId: ServerId): MusicSource? =
                if (serverId == this@SourceContractsTest.let { minimalSource.serverId }) minimalSource else null

            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }

        assertTrue(registry.getUserPlaylists(serverId).isFailure)
        assertTrue(registry.getUserLikedSongs(serverId).isFailure)
        assertTrue(registry.getUserLikedSongIds(serverId).isFailure)
        assertTrue(registry.getUserSavedAlbums(serverId).isFailure)
        assertTrue(registry.getUserFollowedArtists(serverId).isFailure)
        assertTrue(registry.getUserRecentSongs(serverId).isFailure)
        assertTrue(registry.getDailyRecommendSongs(serverId).isFailure)
        assertTrue(registry.getDailyRecommendPlaylists(serverId).isFailure)
        assertTrue(registry.getPersonalFm(serverId).isFailure)
        assertTrue(registry.setSongLiked(serverId, song, true).isFailure)
        assertTrue(registry.checkCollectionSaved(serverId, PluginCollectionType.ALBUM, "a1").isFailure)
        assertTrue(registry.setCollectionSaved(serverId, PluginCollectionType.ALBUM, "a1", true).isFailure)
        assertTrue(registry.createPlaylist(serverId, createReq).isFailure)
        assertTrue(registry.deletePlaylist(serverId, playlist).isFailure)
        assertTrue(registry.addSongsToPlaylist(serverId, playlist, listOf(song)).isFailure)
        assertTrue(registry.removeSongsFromPlaylist(serverId, playlist, listOf(song)).isFailure)
        assertEquals(persistentListOf<AudioQualityTier>(), registry.getAvailableQualities(serverId, song).getOrThrow())

        val missingServerId = ServerId.forPlugin("missing")
        assertTrue(registry.getUserPlaylists(missingServerId).isFailure)
        assertTrue(registry.getAvailableQualities(missingServerId, song).isFailure)
    }

    @Test
    fun v2031AudioByteCachePolicyLocalScriptBackupAndSnapshotContracts() = runBlocking {
        val serverId = ServerId.forPlugin("demo-v2031")
        val installed = InstalledPlugin(pluginId = "demo-v2031", serverId = serverId, name = "Demo v2031")
        assertEquals(StreamCachePolicy.ALLOW, installed.defaultAudioByteCachePolicy)

        val preview = PluginPreviewInfo(
            pluginId = "demo-v2031",
            name = "Demo v2031",
            sourceCode = "module.exports = { platform: 'Demo' };",
            sha256Digest = "abc123",
        )
        assertEquals(StreamCachePolicy.ALLOW, preview.defaultAudioByteCachePolicy)

        // PluginBackupEntry localScriptSource defaults to null and round-trips cleanly.
        val remoteEntry = PluginBackupEntry(
            pluginId = "remote-demo",
            name = "Remote Demo",
            srcUrl = "https://plugins.example.invalid/remote.js",
        )
        assertNull(remoteEntry.localScriptSource)
        assertEquals(remoteEntry, Json.decodeFromString<PluginBackupEntry>(Json.encodeToString(remoteEntry)))

        val localEntry = PluginBackupEntry(
            pluginId = "local-demo",
            name = "Local Demo",
            srcUrl = null,
            localScriptSource = "module.exports = { platform: 'Local Demo' };",
        )
        assertEquals(localEntry, Json.decodeFromString<PluginBackupEntry>(Json.encodeToString(localEntry)))

        // Per-source cache stats aggregation
        val stats = PluginPerSourceCacheStats(
            serverId = serverId,
            streamCacheBytes = 4_000L,
            coverCacheBytes = 1_500L,
            databaseOtherCacheBytes = 300L,
            snapshotCacheBytes = 200L,
        )
        assertEquals(2_000L, stats.otherCacheBytes)
        assertEquals(6_000L, stats.totalBytes)

        // Snapshot entry freshness & default no-op controller behavior
        val snapshot = PluginSnapshotEntry(
            data = PluginHomeShelfFeed(),
            savedAtEpochMs = 1_000_000L,
            accountScopeKey = "acct_hash_1",
        )
        assertTrue(snapshot.isFreshAt(nowEpochMs = 1_000_500L, ttlMs = 1_000L))
        assertFalse(snapshot.isFreshAt(nowEpochMs = 1_001_000L, ttlMs = 1_000L))
        assertFalse(snapshot.isFreshAt(nowEpochMs = 999_999L, ttlMs = 1_000L))

        val noopController = object : PluginSnapshotStorageController {}
        assertEquals(emptyMap<ServerId, Long>(), noopController.getSnapshotCacheUsageByServer())
        assertEquals(0L, noopController.clearSnapshotCache(serverId))
        assertNull(noopController.loadHomeFeedSnapshot(serverId))
        assertNull(noopController.loadDailyRecommendSongsSnapshot(serverId))
        assertNull(noopController.loadUserPlaylistsSnapshot(serverId))
        assertNull(noopController.loadUserSavedAlbumsSnapshot(serverId))
        assertNull(noopController.loadUserFollowedArtistsSnapshot(serverId))
        assertNull(noopController.loadUserLikedSongsSnapshot(serverId))
        assertNull(noopController.loadRecentlyPlayedItems(serverId))
    }
}
