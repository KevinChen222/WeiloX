package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.net.InetAddress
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

    @Test
    fun hostAllowlistMatcherHandlesExactSubdomainWildcardsAndSsrfClassification() {
        // Exact & *.domain matching
        assertTrue(HostAllowlistMatcher.matchesPattern("api.example.com", "api.example.com"))
        assertTrue(HostAllowlistMatcher.matchesPattern("API.EXAMPLE.COM.", "api.example.com"))
        assertFalse(HostAllowlistMatcher.matchesPattern("sub.api.example.com", "api.example.com"))

        assertTrue(HostAllowlistMatcher.matchesPattern("img.cdn.example.com", "*.cdn.example.com"))
        assertTrue(HostAllowlistMatcher.matchesPattern("a.b.cdn.example.com", "*.cdn.example.com"))
        assertFalse(HostAllowlistMatcher.matchesPattern("cdn.example.com", "*.cdn.example.com"))
        assertFalse(HostAllowlistMatcher.matchesPattern("evilcdn.example.com", "*.cdn.example.com"))

        // Malformed patterns rejected
        assertNull(HostAllowlistMatcher.normalizePattern("*."))
        assertNull(HostAllowlistMatcher.normalizePattern("*.com"))
        assertNull(HostAllowlistMatcher.normalizePattern("*example.com"))
        assertNull(HostAllowlistMatcher.normalizePattern("https://api.example.com"))
        assertNull(HostAllowlistMatcher.normalizePattern("*", allowWildcardAll = false))
        assertEquals("*", HostAllowlistMatcher.normalizePattern("*", allowWildcardAll = true))

        // SSRF private, loopback, link-local, CGNAT, obfuscated IPv4, IPv6
        val blockedPrivateHosts = listOf(
            "localhost",
            "sub.localhost",
            "printer.local",
            "127.0.0.1",
            "127.1",
            "0177.0.0.1",
            "0x7f000001",
            "2130706433",
            "0.0.0.0",
            "10.0.0.1",
            listOf(100, 64, 0, 1).joinToString("."),
            "169.254.169.254",
            "172.16.0.1",
            "172.31.255.254",
            "192.168.1.10",
            "224.0.0.1",
            "255.255.255.255",
            "::1",
            "[::1]",
            "::",
            "::ffff:127.0.0.1",
            "::ffff:10.0.0.5",
            "fe80::1",
            "fc00::1",
            "fd12:3456:789a::1",
            "ff02::1",
        )
        for (privateHost in blockedPrivateHosts) {
            assertTrue("Expected private/reserved block for $privateHost", HostAllowlistMatcher.isPrivateOrReservedHost(privateHost))
            assertEquals(
                "Wildcard * must NEVER bypass private-network SSRF block for $privateHost",
                HostAccessDecision.BLOCKED_PRIVATE_NETWORK,
                HostAllowlistMatcher.checkHostAccess(
                    host = privateHost,
                    policy = PluginNetworkPolicy(allowedHosts = listOf("*"), allowPrivateNetwork = false),
                ),
            )
            assertEquals(
                HostAccessDecision.ALLOWED,
                HostAllowlistMatcher.checkHostAccess(
                    host = privateHost,
                    policy = PluginNetworkPolicy(allowedHosts = emptyList(), allowPrivateNetwork = true),
                ),
            )
        }

        // Public hosts & IPs pass SSRF check
        for (publicHost in listOf("api.example.com", "cdn.example.net", "8.8.8.8", "1.1.1.1", "172.32.0.1", "100.128.0.1")) {
            assertFalse("Expected public host $publicHost", HostAllowlistMatcher.isPrivateOrReservedHost(publicHost))
        }

        // DNS rebinding defense via resolvedAddresses
        val restrictedPolicy = PluginNetworkPolicy(
            allowedHosts = listOf("api.example.com", "*.cdn.example.com"),
            allowPrivateNetwork = false,
        )
        assertEquals(
            HostAccessDecision.ALLOWED,
            HostAllowlistMatcher.checkHostAccess(
                host = "api.example.com",
                policy = restrictedPolicy,
                resolvedAddresses = listOf(InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))),
            ),
        )
        assertEquals(
            HostAccessDecision.BLOCKED_PRIVATE_NETWORK,
            HostAllowlistMatcher.checkHostAccess(
                host = "api.example.com",
                policy = restrictedPolicy,
                resolvedAddresses = listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))),
            ),
        )
        assertEquals(
            HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST,
            HostAllowlistMatcher.checkHostAccess(
                host = "other.example.org",
                policy = restrictedPolicy,
            ),
        )
        assertEquals("api.example.com", HostAllowlistMatcher.extractHost("https://API.Example.com:8443/v1/search"))
    }

    @Test
    fun hostAllowlistMatcherAllowsTunFakeIpForPublicDomainsWhileBlockingLiteralsAndPrivateRebinding() {
        val fakeIpV4 = InetAddress.getByAddress(byteArrayOf(198.toByte(), 18, 1, 147.toByte()))
        val fakeIpUpperV4 = InetAddress.getByAddress(byteArrayOf(198.toByte(), 19, 255.toByte(), 1))
        val fakeIpMappedV6 = InetAddress.getByName("::ffff:198.18.1.147")
        val fakeIpNat64V6 = InetAddress.getByName("64:ff9b::198.18.1.147")

        assertTrue(HostAllowlistMatcher.isTunFakeIpAddress(fakeIpV4))
        assertTrue(HostAllowlistMatcher.isTunFakeIpAddress(fakeIpUpperV4))
        assertTrue(HostAllowlistMatcher.isTunFakeIpAddress(fakeIpMappedV6))
        assertTrue(HostAllowlistMatcher.isTunFakeIpAddress(fakeIpNat64V6))
        assertFalse(HostAllowlistMatcher.isTunFakeIpAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))))
        assertFalse(HostAllowlistMatcher.isTunFakeIpAddress(InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 1))))
        assertFalse(HostAllowlistMatcher.isTunFakeIpAddress(InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1))))
        assertFalse(HostAllowlistMatcher.isTunFakeIpAddress(InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()))))

        assertTrue(HostAllowlistMatcher.isIpLiteral("198.18.1.147"))
        assertTrue(HostAllowlistMatcher.isIpLiteral("::ffff:198.18.1.147"))
        assertFalse(HostAllowlistMatcher.isIpLiteral("example.com"))

        // 1. Public domain resolving to TUN Fake-IP (198.18.0.0/15) is ALLOWED.
        assertFalse(HostAllowlistMatcher.isBlockedResolvedAddress("example.com", fakeIpV4))
        assertFalse(HostAllowlistMatcher.isBlockedResolvedAddress("example.com", fakeIpUpperV4))
        assertFalse(HostAllowlistMatcher.isBlockedResolvedAddress("example.com", fakeIpMappedV6))
        assertFalse(HostAllowlistMatcher.isBlockedResolvedAddress("example.com", fakeIpNat64V6))
        assertEquals(
            HostAccessDecision.ALLOWED,
            HostAllowlistMatcher.checkHostAccess(
                host = "example.com",
                policy = PluginNetworkPolicy.UNRESTRICTED,
                resolvedAddresses = listOf(fakeIpV4),
            ),
        )

        // 2. Direct literal IP 198.18.1.147 / 198.19.0.1 / ::ffff:198.18.1.147 remains BLOCKED.
        for (literal in listOf("198.18.1.147", "198.19.0.1", "::ffff:198.18.1.147")) {
            assertTrue("Literal Fake-IP $literal must remain blocked", HostAllowlistMatcher.isPrivateOrReservedHost(literal))
            assertEquals(
                HostAccessDecision.BLOCKED_PRIVATE_NETWORK,
                HostAllowlistMatcher.checkHostAccess(
                    host = literal,
                    policy = PluginNetworkPolicy.UNRESTRICTED,
                    resolvedAddresses = listOf(fakeIpV4),
                ),
            )
            assertTrue(HostAllowlistMatcher.isBlockedResolvedAddress(literal, fakeIpV4))
        }
        assertTrue(HostAllowlistMatcher.isBlockedResolvedAddress("localhost", fakeIpV4))

        // 3. DNS rebinding of a public domain to loopback / RFC1918 / link-local remains BLOCKED.
        val blockedRebindTargets = listOf(
            InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)),
            InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 1)),
            InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1)),
            InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte())),
            InetAddress.getByAddress(byteArrayOf(172.toByte(), 16, 0, 1)),
            InetAddress.getByName("::1"),
            InetAddress.getByName("fe80::1"),
        )
        for (target in blockedRebindTargets) {
            assertTrue(
                "DNS rebinding to ${target.hostAddress} must remain blocked",
                HostAllowlistMatcher.isBlockedResolvedAddress("example.com", target),
            )
            assertEquals(
                HostAccessDecision.BLOCKED_PRIVATE_NETWORK,
                HostAllowlistMatcher.checkHostAccess(
                    host = "example.com",
                    policy = PluginNetworkPolicy.UNRESTRICTED,
                    resolvedAddresses = listOf(target),
                ),
            )
        }
    }

    @Test
    fun permissionDiffDetectsAddedDomainsAndRelaxedPrivateNetwork() {
        val basePolicy = PluginNetworkPolicy(
            allowedHosts = listOf("api.example.com", "*.cdn.example.com"),
            allowPrivateNetwork = false,
        )
        // Same or narrower permissions require no confirmation
        val unchanged = PluginPermissionDiff.compute(
            existingDomains = listOf("api.example.com"),
            existingPolicy = basePolicy,
            incomingDomains = listOf("api.example.com", "img.cdn.example.com"),
            incomingPolicy = basePolicy,
        )
        assertFalse(unchanged.requiresConfirmation)
        assertEquals(emptyList<String>(), unchanged.addedDomains)
        assertFalse(unchanged.relaxedPrivateNetwork)

        // Newly added domain triggers confirmation
        val addedDomain = PluginPermissionDiff.compute(
            existingDomains = listOf("api.example.com"),
            existingPolicy = basePolicy,
            incomingDomains = listOf("api.example.com", "track.example.net"),
            incomingPolicy = basePolicy.copy(allowedHosts = listOf("api.example.com", "*.cdn.example.com", "track.example.net")),
        )
        assertTrue(addedDomain.requiresConfirmation)
        assertEquals(listOf("track.example.net"), addedDomain.addedDomains)
        assertFalse(addedDomain.relaxedPrivateNetwork)

        // Dropping allowlist restrictions from restricted -> unrestricted flags "*"
        val droppedAllowlist = PluginPermissionDiff.compute(
            existingDomains = listOf("api.example.com"),
            existingPolicy = basePolicy,
            incomingDomains = listOf("api.example.com"),
            incomingPolicy = PluginNetworkPolicy.UNRESTRICTED,
        )
        assertTrue(droppedAllowlist.requiresConfirmation)
        assertTrue("*" in droppedAllowlist.addedDomains)

        // Relaxing allowPrivateNetwork false -> true triggers confirmation; true -> false does not
        val relaxed = PluginPermissionDiff.compute(
            existingDomains = listOf("api.example.com"),
            existingPolicy = basePolicy,
            incomingDomains = listOf("api.example.com"),
            incomingPolicy = basePolicy.copy(allowPrivateNetwork = true),
        )
        assertTrue(relaxed.requiresConfirmation)
        assertTrue(relaxed.relaxedPrivateNetwork)

        val tightened = PluginPermissionDiff.compute(
            existingDomains = listOf("api.example.com"),
            existingPolicy = basePolicy.copy(allowPrivateNetwork = true),
            incomingDomains = listOf("api.example.com"),
            incomingPolicy = basePolicy.copy(allowPrivateNetwork = false),
        )
        assertFalse(tightened.requiresConfirmation)
    }

    @Test
    fun requestHeadersTypedVariablesStructuredLyricsSemverAndPaginationContracts() = runBlocking {
        // P0-2: PluginRequestHeaderRule
        val rule = PluginRequestHeaderRule(
            hosts = listOf("img.example.com", "*.cdn.example.com"),
            kinds = setOf(PluginRequestHeaderKind.IMAGE, PluginRequestHeaderKind.AUDIO),
            headers = mapOf("Referer" to "https://example.com/"),
        )
        assertTrue(rule.matches("img.example.com", PluginRequestHeaderKind.IMAGE))
        assertTrue(rule.matches("a.cdn.example.com", PluginRequestHeaderKind.AUDIO))
        assertFalse(rule.matches("cdn.example.com", PluginRequestHeaderKind.IMAGE))
        assertFalse(
            PluginRequestHeaderRule(
                hosts = listOf("*"),
                kinds = setOf(PluginRequestHeaderKind.IMAGE),
                headers = mapOf("Referer" to "https://example.com/"),
            ).matches("img.example.com", PluginRequestHeaderKind.IMAGE),
        )
        assertTrue(PluginRequestHeaderRule.isSafeHeader("Referer", "https://example.com/"))
        assertFalse(PluginRequestHeaderRule.isSafeHeader("Host", "evil.example.com"))
        assertFalse(PluginRequestHeaderRule.isSafeHeader("Content-Length", "10"))
        assertFalse(PluginRequestHeaderRule.isSafeHeader("X-Test", "abc\r\nX-Injected: 1"))
        assertEquals(PluginRequestHeaderKind.IMAGE, PluginRequestHeaderKind.fromWireKey("image"))
        assertEquals(PluginRequestHeaderKind.AUDIO, PluginRequestHeaderKind.fromWireKey("audio"))
        assertEquals(rule, Json.decodeFromString<PluginRequestHeaderRule>(Json.encodeToString(rule)))

        // P0-3: Typed userVariables & SETUP_REQUIRED
        val legacySecret = PluginUserVariableSpec(key = "tok", name = "Token", secret = true)
        assertEquals(PluginVariableType.PASSWORD, legacySecret.type)
        assertEquals(PluginVariableType.PASSWORD, legacySecret.effectiveType)
        assertTrue(legacySecret.isSecret)

        val boolSpec = PluginUserVariableSpec(
            key = "losslessOnly",
            name = "Lossless Only",
            type = PluginVariableType.BOOLEAN,
            helpUrl = "https://docs.example.com/setup",
        )
        assertEquals(PluginVariableType.BOOLEAN, boolSpec.effectiveType)
        assertFalse(boolSpec.isSecret)
        assertEquals("https://docs.example.com/setup", boolSpec.safeHelpUrl)

        val insecureHelp = boolSpec.copy(helpUrl = "http://insecure.example.com/help")
        assertNull(insecureHelp.safeHelpUrl)

        val emptySelect = PluginUserVariableSpec(
            key = "route",
            name = "Route",
            type = PluginVariableType.SELECT,
            options = emptyList(),
        )
        assertEquals(PluginVariableType.TEXT, emptySelect.effectiveType)

        val validSelect = emptySelect.copy(
            options = listOf(PluginVariableOption(value = "auto", label = "Auto")),
        )
        assertEquals(PluginVariableType.SELECT, validSelect.effectiveType)
        assertEquals(PluginErrorCode.SETUP_REQUIRED, PluginErrorCode.fromWireKey("setup_required"))
        assertEquals(PluginErrorCode.SETUP_REQUIRED, PluginErrorCode.fromWireKey("ERR_SETUP"))

        // P1-2: Structured word-timed lyrics JSON
        val structuredRaw = PluginRawLyrics(
            lines = listOf(
                PluginStructuredLyricLine(
                    startMs = 1_000L,
                    endMs = 3_000L,
                    text = "",
                    translation = "你好",
                    words = listOf(
                        PluginStructuredLyricWord(1_000L, 1_800L, "Hello "),
                        PluginStructuredLyricWord(1_800L, 3_000L, "world"),
                    ),
                ),
            ),
        )
        assertFalse(structuredRaw.isEmpty)
        assertTrue(PluginRawLyrics().isEmpty)

        // P1-3: SemVer host version gating
        assertTrue(PluginHostVersionComparator.isHostCompatible(null, "2.0.32"))
        assertTrue(PluginHostVersionComparator.isHostCompatible("2.0.31", "2.0.32"))
        assertTrue(PluginHostVersionComparator.isHostCompatible("v2.0.32", "2.0.32"))
        assertTrue(PluginHostVersionComparator.isHostCompatible("2.0.32-beta.1", "2.0.32"))
        assertFalse(PluginHostVersionComparator.isHostCompatible("2.0.33", "2.0.32"))
        assertFalse(PluginHostVersionComparator.isHostCompatible("2.1", "2.0.32"))
        assertFalse(PluginHostVersionComparator.isHostCompatible("2.0.32", "2.0.32-beta.1"))
        assertTrue(PluginHostVersionComparator.isHostCompatible("2.0.32-alpha.2", "2.0.32-alpha.10"))
        assertFalse(PluginHostVersionComparator.isHostCompatible("2.0.32", ""))
        assertTrue(PluginHostVersionComparator.isNewerVersion("2.2.0", "2.1.0"))
        assertFalse(PluginHostVersionComparator.isNewerVersion("2.1.0", "2.1.0"))
        assertFalse(PluginHostVersionComparator.isNewerVersion("2.0.9", "2.1.0"))

        // Artist pagination + P2-1 + P2-2 contracts
        val serverId = ServerId.forPlugin("v2032-demo")
        val artist = Artist(id = "art-1", serverId = serverId, name = "Demo Artist")
        val album1 = Album(id = "alb-1", serverId = serverId, title = "Album 1", displayArtist = "Demo Artist")
        val song1 = Song(id = "s-1", serverId = serverId, title = "Song 1", displayArtist = "Demo Artist")
        val playlist1 = Playlist(id = "pl-1", serverId = serverId, name = "Playlist 1")

        val detail = PluginArtistDetail(
            artist = artist,
            songs = PluginCatalogPage(items = persistentListOf(song1), page = 1, isEnd = true),
            albums = PluginCatalogPage(items = persistentListOf(album1), page = 1, isEnd = false),
        )
        assertFalse(detail.albumsIsEnd)
        assertEquals(2, detail.albumsNextPage)
        assertTrue(detail.songsIsEnd)
        assertNull(detail.songsNextPage)

        val defaultCaps = SourceCapabilities()
        assertFalse(defaultCaps.supportsSearchSuggestions)
        assertFalse(defaultCaps.supportsPlaylistRename)
        assertFalse(defaultCaps.supportsPlaylistReorder)

        val sourceWithWorks = object : MusicSource {
            override val serverId: ServerId = serverId
            override val displayName: String = "Works Source"
            override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT

            override suspend fun getArtistWorks(
                artist: Artist,
                type: PluginSearchType,
                page: Int,
            ): Result<PluginSearchResult> = Result.success(
                PluginSearchResult(
                    query = artist.id,
                    type = type,
                    page = page,
                    isEnd = page >= 2,
                    songs = if (type == PluginSearchType.SONG) persistentListOf(song1) else persistentListOf(),
                    albums = if (type == PluginSearchType.ALBUM) persistentListOf(album1) else persistentListOf(),
                ),
            )

            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia? = null
        }
        val registry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> =
                MutableStateFlow(persistentListOf(sourceWithWorks))

            override fun getSource(serverId: ServerId): MusicSource? =
                if (serverId == sourceWithWorks.serverId) sourceWithWorks else null

            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }

        val albumsPage1 = registry.getArtistAlbums(serverId, artist, page = 1).getOrThrow()
        assertEquals(listOf(album1), albumsPage1.items)
        assertFalse(albumsPage1.isEnd)
        val albumsPage2 = registry.getArtistAlbums(serverId, artist, page = 2).getOrThrow()
        assertTrue(albumsPage2.isEnd)
        val songsPage1 = registry.getArtistSongs(serverId, artist, page = 1).getOrThrow()
        assertEquals(listOf(song1), songsPage1.items)
        assertEquals(persistentListOf<String>(), registry.getSearchSuggestions(serverId, "demo").getOrThrow())
        assertTrue(registry.renamePlaylist(serverId, playlist1, "Renamed").isFailure)
        assertTrue(registry.reorderPlaylistTracks(serverId, playlist1, 0, 1).isFailure)

        // InstalledPlugin / PluginPreviewInfo / PluginUpdateAvailability defaults
        val installed = InstalledPlugin(
            pluginId = "v2032-demo",
            serverId = serverId,
            name = "Demo",
            availableUpdateVersion = "2.2.0",
            lastUpdateCheckMs = 123_456L,
        )
        assertEquals(PluginNetworkPolicy.UNRESTRICTED, installed.networkPolicy)
        assertEquals(emptyList<PluginRequestHeaderRule>(), installed.requestHeaders)
        assertNull(installed.minHostVersion)
        assertTrue(installed.hasAvailableUpdate)
        assertEquals("2.2.0", installed.availableUpdateVersion)
        assertEquals(123_456L, installed.lastUpdateCheckMs)

        val availability = PluginUpdateAvailability(
            pluginId = "v2032-demo",
            currentVersion = "2.1.0",
            availableVersion = "2.2.0",
            hasUpdate = true,
        )
        assertTrue(availability.hasUpdate)
    }

    @Test
    fun v2033PlaylistAndAlbumPaginationContractsAndDefaultDelegation() = runBlocking {
        val serverId = ServerId.forPlugin("v2033-pagination-demo")
        val playlist = Playlist(id = "pl-266", serverId = serverId, name = "Long Mix", songCount = 266)
        val album = Album(id = "alb-135", serverId = serverId, title = "Anthology", displayArtist = "Demo Artist", songCount = 135)
        val song1 = Song(id = "s-1", serverId = serverId, title = "Track 1", displayArtist = "Demo Artist")
        val song2 = Song(id = "s-101", serverId = serverId, title = "Track 101", displayArtist = "Demo Artist")

        // Default backward-compatible constructors resolve songsIsEnd=true, songsNextPage=null.
        val emptyPlaylistDetail = PluginPlaylistDetail(playlist = playlist)
        assertTrue(emptyPlaylistDetail.songsIsEnd)
        assertTrue(emptyPlaylistDetail.isEnd)
        assertNull(emptyPlaylistDetail.songsNextPage)

        val emptyAlbumDetail = PluginAlbumDetail(album = album)
        assertTrue(emptyAlbumDetail.songsIsEnd)
        assertTrue(emptyAlbumDetail.isEnd)
        assertNull(emptyAlbumDetail.songsNextPage)

        // Non-end page automatically derives songsIsEnd=false and songsNextPage=page+1.
        val pagedPlaylist = PluginPlaylistDetail(
            playlist = playlist,
            page = PluginCatalogPage(items = persistentListOf(song1), page = 1, isEnd = false),
        )
        assertFalse(pagedPlaylist.songsIsEnd)
        assertFalse(pagedPlaylist.isEnd)
        assertEquals(2, pagedPlaylist.songsNextPage)

        val pagedAlbum = PluginAlbumDetail(
            album = album,
            page = PluginCatalogPage(items = persistentListOf(song1), page = 2, isEnd = false),
        )
        assertFalse(pagedAlbum.songsIsEnd)
        assertFalse(pagedAlbum.isEnd)
        assertEquals(3, pagedAlbum.songsNextPage)

        // Explicit songsIsEnd / songsNextPage overrides are honored.
        val explicitPlaylist = PluginPlaylistDetail(
            playlist = playlist,
            page = PluginCatalogPage(items = persistentListOf(song1), page = 1, isEnd = true),
            songsIsEnd = false,
            songsNextPage = 4,
        )
        assertFalse(explicitPlaylist.songsIsEnd)
        assertFalse(explicitPlaylist.isEnd)
        assertEquals(4, explicitPlaylist.songsNextPage)

        // Default MusicSource.getPlaylistSongs / getAlbumSongs delegate cleanly to getPlaylistDetail / getAlbumDetail.
        val source = object : MusicSource {
            override val serverId: ServerId = serverId
            override val displayName: String = "Paged Source"
            override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT

            override suspend fun getPlaylistDetail(
                playlist: Playlist,
                page: Int,
            ): Result<PluginPlaylistDetail> = Result.success(
                PluginPlaylistDetail(
                    playlist = playlist,
                    page = PluginCatalogPage(
                        items = persistentListOf(if (page == 1) song1 else song2),
                        page = page,
                        isEnd = page >= 2,
                    ),
                ),
            )

            override suspend fun getAlbumDetail(
                album: Album,
                page: Int,
            ): Result<PluginAlbumDetail> = Result.success(
                PluginAlbumDetail(
                    album = album,
                    page = PluginCatalogPage(
                        items = persistentListOf(if (page == 1) song1 else song2),
                        page = page,
                        isEnd = page >= 2,
                    ),
                ),
            )

            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia? = null
        }
        val registry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> =
                MutableStateFlow(persistentListOf(source))

            override fun getSource(serverId: ServerId): MusicSource? =
                if (serverId == source.serverId) source else null

            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }

        val plPage1 = registry.getPlaylistSongs(serverId, playlist, page = 1).getOrThrow()
        assertEquals(listOf(song1), plPage1.items)
        assertEquals(1, plPage1.page)
        assertFalse(plPage1.isEnd)

        val plPage2 = registry.getPlaylistSongs(serverId, playlist, page = 2).getOrThrow()
        assertEquals(listOf(song2), plPage2.items)
        assertEquals(2, plPage2.page)
        assertTrue(plPage2.isEnd)

        val albPage1 = registry.getAlbumSongs(serverId, album, page = 1).getOrThrow()
        assertEquals(listOf(song1), albPage1.items)
        assertFalse(albPage1.isEnd)

        val albPage2 = registry.getAlbumSongs(serverId, album, page = 2).getOrThrow()
        assertEquals(listOf(song2), albPage2.items)
        assertTrue(albPage2.isEnd)

        val missingServerId = ServerId.forPlugin("missing-v2033")
        assertTrue(registry.getPlaylistSongs(missingServerId, playlist, page = 1).isFailure)
        assertTrue(registry.getAlbumSongs(missingServerId, album, page = 1).isFailure)
    }

    @Test
    fun v2035MultiFilePluginPackageContractsAndDefaults() {
        val serverId = ServerId.forPlugin("v2035-zip-demo")

        // InstalledPlugin defaults cleanly to SINGLE_JS with 1 file and null iconFilePath.
        val legacyInstalled = InstalledPlugin(
            pluginId = "v2035-zip-demo",
            serverId = serverId,
            name = "Legacy Script",
        )
        assertEquals(PluginPackageFormat.SINGLE_JS, legacyInstalled.packageFormat)
        assertFalse(legacyInstalled.isZipPackage)
        assertNull(legacyInstalled.iconFilePath)
        assertEquals(1, legacyInstalled.packageFileCount)

        val zipInstalled = InstalledPlugin(
            pluginId = "v2035-zip-demo",
            serverId = serverId,
            name = "Modular Pkg",
            packageFormat = PluginPackageFormat.ZIP_PACKAGE,
            iconFilePath = "/tmp/weilox_plugins/packages/v2035-zip-demo/icon.png",
            packageFileCount = 8,
        )
        assertEquals(PluginPackageFormat.ZIP_PACKAGE, zipInstalled.packageFormat)
        assertTrue(zipInstalled.isZipPackage)
        assertEquals("/tmp/weilox_plugins/packages/v2035-zip-demo/icon.png", zipInstalled.iconFilePath)
        assertEquals(8, zipInstalled.packageFileCount)

        // PluginPreviewInfo defaults cleanly and preserves value equality with Base64 strings.
        val zipPreviewA = PluginPreviewInfo(
            pluginId = "v2035-zip-demo",
            name = "Modular Pkg",
            sourceCode = "module.exports = {};",
            sha256Digest = "abc123",
            packageFormat = PluginPackageFormat.ZIP_PACKAGE,
            iconBase64 = "iVBORw0KGgo=",
            packageFileCount = 8,
            packageBytesBase64 = "UEsDBAo=",
        )
        val zipPreviewB = zipPreviewA.copy()
        assertEquals(zipPreviewA, zipPreviewB)
        assertEquals(zipPreviewA.hashCode(), zipPreviewB.hashCode())
        assertTrue(zipPreviewA.isZipPackage)

        // PluginBackupEntry localPackageBase64 defaults to null and serializes/deserializes cleanly.
        val legacyBackupJson = """{"pluginId":"mf_demo","name":"Demo"}"""
        val decodedLegacy = Json.decodeFromString<PluginBackupEntry>(legacyBackupJson)
        assertNull(decodedLegacy.localScriptSource)
        assertNull(decodedLegacy.localPackageBase64)

        val zipBackup = PluginBackupEntry(
            pluginId = "v2035-zip-demo",
            name = "Modular Pkg",
            version = "1.0.0",
            localPackageBase64 = "UEsDBAo=",
        )
        val encodedZipBackup = Json.encodeToString(zipBackup)
        assertEquals(zipBackup, Json.decodeFromString<PluginBackupEntry>(encodedZipBackup))
    }
}
