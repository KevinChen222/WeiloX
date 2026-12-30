package com.amplayer.navidrome.ui.artwork

import android.content.ComponentCallbacks2
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import com.amplayer.navidrome.AppMemoryTrimPolicy
import com.amplayer.navidrome.shouldTrimAnimatedArtworkWarmRamCache
import com.amplayer.navidrome.automation.AppAutomationStateProvider
import com.amplayer.navidrome.automation.diagnostics.AnimatedArtworkDiagnosticsSource
import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupManager
import com.amplayer.navidrome.backup.V2ExportAssessment
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.designsystem.cover.NowPlayingLiveCoverPainterHolder
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSample
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.ArtworkContentBounds
import com.amplayer.navidrome.core.designsystem.theme.HctColorMath
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.miniplayer.MiniPlayerMorphDirection
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDecoderState
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDiagnosticsBridge
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkPlaybackPhase
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy
import com.amplayer.navidrome.core.source.AnimatedArtworkSourceKind
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
import com.amplayer.navidrome.ui.MiniPlayerSnapshot
import com.amplayer.navidrome.ui.browse.resolveNowPlayingPlaybackStateSnapshot
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.reconcileNowPlayingFrame0PlaybackState
import com.amplayer.navidrome.ui.resolveVerifiedDynamicArtworkSong
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import com.amplayer.navidrome.ui.settings.TARGET_ANIMATED_ARTWORK_ENABLED
import com.amplayer.navidrome.ui.settings.TARGET_ANIMATED_ARTWORK_EXTERNAL_ENABLED
import com.amplayer.navidrome.ui.settings.TARGET_ANIMATED_ARTWORK_EXTERNAL_URL
import com.amplayer.navidrome.ui.settings.TARGET_ANIMATED_ARTWORK_WIFI_ONLY
import com.amplayer.navidrome.ui.shouldClaimNowPlayingArtworkOcclusion
import java.io.File
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AnimatedArtworkContractAndAutomationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        AnimatedArtworkDiagnosticsBridge.resetForTesting()
        DiagnosticsGate.reset()
    }

    @After
    fun tearDown() {
        AnimatedArtworkDiagnosticsBridge.resetForTesting()
        DiagnosticsGate.reset()
    }

    @Test
    fun `local album directory sidecar detection respects filename priority and works offline`() = runTest {
        val albumDir = tempFolder.newFolder("FleetwoodMac")
        val trackFile = File(albumDir, "01 - Monday Morning.flac").apply { writeBytes(ByteArray(16)) }
        File(albumDir, "cover.mov").writeBytes(ByteArray(32))
        File(albumDir, "motion.mp4").writeBytes(ByteArray(32))
        File(albumDir, "animated_cover.mp4").writeBytes(ByteArray(32))

        val album = Album(
            id = "loc_alb_1",
            serverId = ServerId("local_folder:1"),
            title = "Fleetwood Mac",
            displayArtist = "Fleetwood Mac",
        )
        val song = Song(
            id = "loc_song_1",
            serverId = album.serverId,
            title = "Monday Morning",
            albumId = album.id,
            displayArtist = "Fleetwood Mac",
            path = trackFile.absolutePath,
        )

        var externalCalls = 0
        val resolver = AnimatedArtworkResolver(
            sourceRegistryProvider = { null },
            externalHttpFetcher = {
                externalCalls++
                null
            },
        )
        val spec = resolver.resolve(
            album = album,
            songs = listOf(song),
            prefs = AnimatedArtworkPrefsSnapshot(enabled = true, wifiOnly = true, externalSourceEnabled = false),
            isWifiConnected = false, // 100% offline!
        )

        assertNotNull(spec)
        assertEquals(AnimatedArtworkSourceKind.LOCAL_SIDECAR, spec!!.sourceKind)
        assertTrue(spec.squareVideoUrl!!.endsWith("/animated_cover.mp4"))
        assertEquals("video/mp4", spec.mimeType)
        assertFalse(spec.allowsDiskCache)
        assertEquals(0, externalCalls)
    }

    @Test
    fun `external source defaults OFF and rejects unsafe urls or embedded credentials`() = runTest {
        val defaults = AnimatedArtworkPrefsSnapshot()
        assertTrue(defaults.enabled)
        assertTrue(defaults.wifiOnly)
        assertFalse("External animated artwork source MUST default OFF", defaults.externalSourceEnabled)
        assertEquals("", defaults.externalEndpointUrl)

        assertNull(AnimatedArtworkPrefsSnapshot.sanitizeExternalEndpointUrl(""))
        assertNull(AnimatedArtworkPrefsSnapshot.sanitizeExternalEndpointUrl("javascript:alert(1)"))
        assertNull(AnimatedArtworkPrefsSnapshot.sanitizeExternalEndpointUrl("file:///etc/passwd"))
        assertNull(AnimatedArtworkPrefsSnapshot.sanitizeExternalEndpointUrl("https://user:secret@example.com/api"))
        assertEquals(
            "https://art.example.com/v1/lookup",
            AnimatedArtworkPrefsSnapshot.sanitizeExternalEndpointUrl("  https://art.example.com/v1/lookup  "),
        )

        val album = Album(
            id = "alb_remote",
            serverId = ServerId("plugin:demo@1"),
            title = "Rumours",
            displayArtist = "Fleetwood Mac",
            year = 1977,
        )
        var fetchedUrls = mutableListOf<String>()
        val resolver = AnimatedArtworkResolver(
            sourceRegistryProvider = { null },
            externalHttpFetcher = { url ->
                fetchedUrls += url
                """{"squareVideoUrl":"https://cdn.example.com/rumours-sq.mp4","tallVideoUrl":"https://cdn.example.com/rumours-tall.mp4","aspectRatio":0.75}"""
            },
        )

        // Default OFF -> zero external requests even if endpoint URL is configured
        val offResult = resolver.resolve(
            album = album,
            songs = emptyList(),
            prefs = AnimatedArtworkPrefsSnapshot(
                enabled = true,
                externalSourceEnabled = false,
                externalEndpointUrl = "https://art.example.com/v1/lookup",
            ),
            isWifiConnected = true,
        )
        assertNull(offResult)
        assertTrue(fetchedUrls.isEmpty())

        // Enabled + Wi-Fi -> resolves external spec
        val onResult = resolver.resolve(
            album = album,
            songs = emptyList(),
            prefs = AnimatedArtworkPrefsSnapshot(
                enabled = true,
                wifiOnly = true,
                externalSourceEnabled = true,
                externalEndpointUrl = "https://art.example.com/v1/lookup",
            ),
            isWifiConnected = true,
        )
        assertNotNull(onResult)
        assertEquals(AnimatedArtworkSourceKind.PLUGIN_EXTERNAL, onResult!!.sourceKind)
        assertEquals("https://cdn.example.com/rumours-tall.mp4", onResult.preferredVideoUrl(preferTall = true))
        assertEquals(1, fetchedUrls.size)
    }

    @Test
    fun `plugin AnimatedArtworkFacet resolves native server artwork cleanly and degrades to null when unsupported`() = runTest {
        val pluginServerId = ServerId("plugin:weilox.navidrome@home")
        val album = Album(
            id = "nv_alb_42",
            serverId = pluginServerId,
            title = "Fleetwood Mac (Deluxe)",
            displayArtist = "Fleetwood Mac",
        )
        val fakeSource = object : MusicSource {
            override val serverId: ServerId = pluginServerId
            override val displayName: String = "Navidrome Home"
            override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsAnimatedArtwork = true,
            )

            override suspend fun resolveStream(
                song: Song,
                qualityTier: com.amplayer.navidrome.core.source.AudioQualityTier,
                forceRefresh: Boolean,
            ) = null

            override suspend fun getAnimatedArtwork(album: Album): Result<PluginAnimatedArtworkSpec?> =
                Result.success(
                    PluginAnimatedArtworkSpec(
                        squareVideoUrl = "https://nas.example.com/rest/download?id=vid1",
                        mimeType = "video/mp4",
                        sourceKind = AnimatedArtworkSourceKind.NATIVE_SERVER,
                    ),
                )
        }
        val registry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(persistentListOf(fakeSource))
            override fun getSource(serverId: ServerId): MusicSource? = if (serverId == pluginServerId) fakeSource else null
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }
        val resolver = AnimatedArtworkResolver(
            sourceRegistryProvider = { registry },
            externalHttpFetcher = { null },
        )

        val resolved = resolver.resolve(
            album = album,
            songs = emptyList(),
            prefs = AnimatedArtworkPrefsSnapshot(enabled = true),
            isWifiConnected = true,
        )
        assertNotNull(resolved)
        assertEquals(AnimatedArtworkSourceKind.NATIVE_SERVER, resolved!!.sourceKind)
        assertEquals("https://nas.example.com/rest/download?id=vid1", resolved.squareVideoUrl)
    }

    @Test
    fun `automation targets state extras L2 diagnostics and backup v6 stay aligned`() = runTest {
        // 1. SettingsAutomation L1 targets & edges
        val contributor = SettingsAutomationContributor()
        val targetsById = contributor.targets().associateBy { it.id }
        assertNotNull(targetsById[TARGET_ANIMATED_ARTWORK_ENABLED])
        assertNotNull(targetsById[TARGET_ANIMATED_ARTWORK_WIFI_ONLY])
        assertNotNull(targetsById[TARGET_ANIMATED_ARTWORK_EXTERNAL_ENABLED])
        assertNotNull(targetsById[TARGET_ANIMATED_ARTWORK_EXTERNAL_URL])
        assertTrue(targetsById[TARGET_ANIMATED_ARTWORK_EXTERNAL_URL]!!.protectedFromMutation)
        assertEquals("switch", targetsById[TARGET_ANIMATED_ARTWORK_ENABLED]!!.type)
        assertEquals("switch", targetsById[TARGET_ANIMATED_ARTWORK_WIFI_ONLY]!!.type)
        assertEquals("switch", targetsById[TARGET_ANIMATED_ARTWORK_EXTERNAL_ENABLED]!!.type)

        val edgeParents = contributor.edges().associate { it.nodeId to it.parentId }
        assertEquals("settings.appearance", edgeParents[TARGET_ANIMATED_ARTWORK_ENABLED])
        assertEquals("settings.appearance", edgeParents[TARGET_ANIMATED_ARTWORK_WIFI_ONLY])
        assertEquals("settings.appearance", edgeParents[TARGET_ANIMATED_ARTWORK_EXTERNAL_ENABLED])

        // 2. /v1/state extras (live cached playing + paused visual hold with audio_paused)
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.PLAYER,
            phase = AnimatedArtworkPlaybackPhase.PLAYING,
            activeDecoders = 1,
            firstFrameRendered = true,
            cacheHit = true,
            visualDynamicActive = true,
        )
        val stateProvider = AppAutomationStateProvider(
            activeServerIdProvider = { ServerId("local_folder:1") },
            sessionEpochProvider = { 7L },
            playbackStateProvider = { PlaybackUiState(isPlaying = true) },
            currentRouteProvider = { "player" },
        )
        val stateSnap = stateProvider.currentHostState()
        assertEquals("player", stateSnap.extras[AppAutomationStateProvider.EXTRA_ANIMATED_ARTWORK_OWNER])
        assertEquals("playing", stateSnap.extras[AppAutomationStateProvider.EXTRA_ANIMATED_ARTWORK_STATE])
        assertEquals("1", stateSnap.extras[AppAutomationStateProvider.EXTRA_ANIMATED_ARTWORK_ACTIVE_DECODERS])
        assertEquals("true", stateSnap.extras[AppAutomationStateProvider.EXTRA_ANIMATED_ARTWORK_CACHE_HIT])
        assertEquals("true", stateSnap.extras[AppAutomationStateProvider.EXTRA_ANIMATED_ARTWORK_VISUAL_ACTIVE])
        assertNull(stateSnap.extras[AppAutomationStateProvider.EXTRA_ANIMATED_ARTWORK_PAUSE_REASON])

        // 3. L2 DiagnosticsGate-gated source
        val diagSource = AnimatedArtworkDiagnosticsSource()
        val offJson = diagSource.collectSnapshotJson(correlationId = "c1", maxBytes = 4096)
        assertTrue(offJson.contains("\"active\":false"))
        assertTrue(offJson.contains("\"activeDecoders\":0"))

        DiagnosticsGate.enable(DiagnosticsGate.BIT_ARTWORK_COVER)
        val onJson = diagSource.collectSnapshotJson(correlationId = "c2", maxBytes = 4096)
        assertTrue(onJson.contains("\"active\":true"))
        assertTrue(onJson.contains("\"owner\":\"player\""))
        assertTrue(onJson.contains("\"state\":\"playing\""))
        assertTrue(onJson.contains("\"activeDecoders\":1"))
        assertTrue(onJson.contains("\"cacheHit\":true"))
        assertTrue(onJson.contains("\"visualDynamicActive\":true"))

        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.PLAYER,
            phase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
            activeDecoders = 0,
            firstFrameRendered = false,
            pauseReason = "audio_paused",
            cacheHit = true,
            visualDynamicActive = true,
        )
        val pausedStateSnap = stateProvider.currentHostState()
        assertEquals("paused_fallback", pausedStateSnap.extras[AppAutomationStateProvider.EXTRA_ANIMATED_ARTWORK_STATE])
        assertEquals("0", pausedStateSnap.extras[AppAutomationStateProvider.EXTRA_ANIMATED_ARTWORK_ACTIVE_DECODERS])
        assertEquals("true", pausedStateSnap.extras[AppAutomationStateProvider.EXTRA_ANIMATED_ARTWORK_CACHE_HIT])
        assertEquals("true", pausedStateSnap.extras[AppAutomationStateProvider.EXTRA_ANIMATED_ARTWORK_VISUAL_ACTIVE])
        assertEquals("audio_paused", pausedStateSnap.extras[AppAutomationStateProvider.EXTRA_ANIMATED_ARTWORK_PAUSE_REASON])

        // 4. Backup v6 round-trip & v2 downgrade clear
        val payload = AmPlayerBackupPayload(
            animatedArtworkEnabled = true,
            animatedArtworkWifiOnly = false,
            animatedArtworkExternalEnabled = false,
        )
        val encoded = BackupManager.encode(payload)
        val decoded = BackupManager.decode(encoded).getOrThrow()
        assertEquals(true, decoded.animatedArtworkEnabled)
        assertEquals(false, decoded.animatedArtworkWifiOnly)
        assertEquals(false, decoded.animatedArtworkExternalEnabled)

        val v2 = BackupManager.assessV2Export(payload) as V2ExportAssessment.Lossless
        assertNull(v2.payload.animatedArtworkEnabled)
        assertNull(v2.payload.animatedArtworkWifiOnly)
        assertNull(v2.payload.animatedArtworkExternalEnabled)
    }

    @Test
    fun `saf content uri parent derivation sibling priority mime types and center-crop scaling work cleanly`() = runTest {
        val safSongUri =
            "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FWeiloXAnimTest/document/primary%3AMusic%2FWeiloXAnimTest%2FAlbumColor%2F01_Chromatic_Pulse.flac"
        val parsed = LocalAnimatedArtworkSidecarResolver.parseSafContentUri(safSongUri)
        assertNotNull(parsed)
        assertEquals("com.android.externalstorage.documents", parsed!!.authority)
        assertEquals("primary:Music/WeiloXAnimTest", parsed.treeDocumentId)
        assertEquals("primary:Music/WeiloXAnimTest/AlbumColor/01_Chromatic_Pulse.flac", parsed.documentId)

        val parentDocId = LocalAnimatedArtworkSidecarResolver.deriveSafParentDocumentId(
            documentId = parsed.documentId,
            treeDocumentId = parsed.treeDocumentId,
        )
        assertEquals("primary:Music/WeiloXAnimTest/AlbumColor", parentDocId)

        // Clamping: file sitting directly inside tree root never escapes above tree root
        val rootChildParent = LocalAnimatedArtworkSidecarResolver.deriveSafParentDocumentId(
            documentId = "primary:Music/WeiloXAnimTest/track.flac",
            treeDocumentId = "primary:Music/WeiloXAnimTest",
        )
        assertEquals("primary:Music/WeiloXAnimTest", rootChildParent)

        // Volume-root file (colon with no slash after it)
        val volumeRootParent = LocalAnimatedArtworkSidecarResolver.deriveSafParentDocumentId(
            documentId = "primary:track.flac",
            treeDocumentId = "primary:",
        )
        assertEquals("primary:", volumeRootParent)

        // Sibling priority: animated_cover.mp4 wins over cover.mov; directories & 0-byte files ignored
        val entries = listOf(
            SidecarChildEntry("doc_dir", "animated_cover.mp4", "vnd.android.document/directory", 0L, isDirectory = true),
            SidecarChildEntry("doc_zero", "cover_animated.mp4", "video/mp4", 0L, isDirectory = false),
            SidecarChildEntry("doc_mov", "cover.mov", "video/quicktime", 512_000L, isDirectory = false),
            SidecarChildEntry("doc_motion", "motion.mp4", "video/mp4", 900_000L, isDirectory = false),
        )
        val selected = LocalAnimatedArtworkSidecarResolver.selectBestSidecarEntry(entries)
        assertNotNull(selected)
        assertEquals("doc_motion", selected!!.documentId)
        assertEquals("video/mp4", LocalAnimatedArtworkSidecarResolver.resolveSidecarMimeType(selected.displayName, selected.mimeType))
        assertEquals("video/quicktime", LocalAnimatedArtworkSidecarResolver.resolveSidecarMimeType("cover.mov", null))

        val childUri = LocalAnimatedArtworkSidecarResolver.buildSafDocumentUriString(
            authority = parsed.authority,
            treeDocumentId = parsed.treeDocumentId!!,
            childDocumentId = "primary:Music/WeiloXAnimTest/AlbumColor/animated_cover.mp4",
        )
        assertTrue(childUri.startsWith("content://com.android.externalstorage.documents/tree/"))
        assertTrue(childUri.contains("animated_cover.mp4"))

        // Late-arriving local songs: empty-songs initial resolve must NOT negatively cache null
        var sidecarCalls = 0
        val resolver = AnimatedArtworkResolver(
            sourceRegistryProvider = { null },
            externalHttpFetcher = { null },
            localSidecarResolver = { _, songList ->
                sidecarCalls++
                if (songList.isEmpty()) null else PluginAnimatedArtworkSpec(
                    squareVideoUrl = childUri,
                    mimeType = "video/mp4",
                    cacheControl = "no-store",
                    sourceKind = AnimatedArtworkSourceKind.LOCAL_SIDECAR,
                )
            },
        )
        val localAlbum = Album(
            id = "local_alb_saf",
            serverId = ServerId("${ServerId.LOCAL_PREFIX}1"),
            title = "AlbumColor",
            displayArtist = "WeiloX Synth",
        )
        assertTrue(localAlbum.serverId.isLocalFolderId)
        assertNull(resolver.resolve(localAlbum, emptyList(), AnimatedArtworkPrefsSnapshot(enabled = true), isWifiConnected = false))
        val afterSongs = resolver.resolve(
            album = localAlbum,
            songs = listOf(Song(id = "s1", serverId = localAlbum.serverId, title = "Pulse", displayArtist = "WeiloX Synth", path = safSongUri)),
            prefs = AnimatedArtworkPrefsSnapshot(enabled = true),
            isWifiConnected = false,
        )
        assertNotNull(afterSongs)
        assertEquals(childUri, afterSongs!!.squareVideoUrl)
        assertEquals(2, sidecarCalls)

        // Center-crop scale preserves 1:1 and 3:4 aspect ratios cleanly
        val (sqX, sqY) = FeatheredAnimatedArtworkView.computeCenterCropScale(1080, 1080, 1.0f)
        assertEquals(1f, sqX, 1e-4f)
        assertEquals(1f, sqY, 1e-4f)
        val (tallViewX, tallViewY) = FeatheredAnimatedArtworkView.computeCenterCropScale(1080, 1210, 1.0f)
        assertTrue("Square video inside slightly taller stage must scale X to center-crop", tallViewX > 1.1f)
        assertEquals(1f, tallViewY, 1e-4f)
    }

    @Test
    fun `plugin hot-reload update and uninstall auto-invalidate matching animated artwork cache entries only`() = runTest {
        val navHome = ServerId("plugin:weilox.navidrome@home")
        val navOffice = ServerId("plugin:weilox.navidrome@office")
        val otherServer = ServerId("plugin:weilox.navidrome2@main")

        var navVideoUrl = "https://nas.example.com/v1/anim.mp4"
        var navHomeCalls = 0
        var navOfficeCalls = 0
        var otherCalls = 0

        fun fakeSourceFor(serverId: ServerId, urlProvider: () -> String, onCall: () -> Unit): MusicSource =
            object : MusicSource {
                override val serverId: ServerId = serverId
                override val displayName: String = serverId.value
                override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                    supportsAnimatedArtwork = true,
                )

                override suspend fun resolveStream(
                    song: Song,
                    qualityTier: com.amplayer.navidrome.core.source.AudioQualityTier,
                    forceRefresh: Boolean,
                ) = null

                override suspend fun getAnimatedArtwork(album: Album): Result<PluginAnimatedArtworkSpec?> {
                    onCall()
                    return Result.success(
                        PluginAnimatedArtworkSpec(
                            squareVideoUrl = urlProvider(),
                            mimeType = "video/mp4",
                            sourceKind = AnimatedArtworkSourceKind.NATIVE_SERVER,
                        ),
                    )
                }
            }

        val sourcesById = mapOf(
            navHome to fakeSourceFor(navHome, { navVideoUrl }, { navHomeCalls++ }),
            navOffice to fakeSourceFor(navOffice, { navVideoUrl }, { navOfficeCalls++ }),
            otherServer to fakeSourceFor(otherServer, { "https://other.example.com/static.mp4" }, { otherCalls++ }),
        )
        val registry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(persistentListOf())
            override fun getSource(serverId: ServerId): MusicSource? = sourcesById[serverId]
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }

        val pluginNavHomeV1 = InstalledPlugin(
            pluginId = "weilox.navidrome@home",
            serverId = navHome,
            name = "Navidrome Home",
            version = "1.0.0",
            contentSha256 = "sha-v1",
            updatedAtEpochMs = 1_000L,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsAnimatedArtwork = true),
            packageId = "weilox.navidrome",
            instanceId = "home",
        )
        val pluginNavOfficeV1 = InstalledPlugin(
            pluginId = "weilox.navidrome@office",
            serverId = navOffice,
            name = "Navidrome Office",
            version = "1.0.0",
            contentSha256 = "sha-v1",
            updatedAtEpochMs = 1_000L,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsAnimatedArtwork = true),
            packageId = "weilox.navidrome",
            instanceId = "office",
        )
        val pluginOtherV1 = InstalledPlugin(
            pluginId = "weilox.navidrome2@main",
            serverId = otherServer,
            name = "Other Plugin",
            version = "1.0.0",
            contentSha256 = "sha-other",
            updatedAtEpochMs = 1_000L,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsAnimatedArtwork = true),
            packageId = "weilox.navidrome2",
            instanceId = "main",
        )

        val pluginsFlow = MutableStateFlow(persistentListOf(pluginNavHomeV1, pluginNavOfficeV1, pluginOtherV1))
        val fakePluginManager = object : PluginManager {
            override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = pluginsFlow
            override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?) = error("unused")
            override suspend fun previewPluginFromUrl(url: String) = error("unused")
            override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> = error("unused")
            override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> = error("unused")
            override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean) = Result.success(Unit)
            override suspend fun uninstallPlugin(pluginId: String) = Result.success(Unit)
            override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?) = Result.success(Unit)
            override suspend fun getUserVariables(pluginId: String) = emptyMap<String, String>()
            override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>) = error("unused")
            override suspend fun startQrLogin(pluginId: String) = error("unused")
            override suspend fun pollQrLogin(pluginId: String, key: String) = error("unused")
            override suspend fun submitWebAuthCookies(pluginId: String, cookiesByDomain: Map<String, Map<String, String>>, rawCookieHeader: String?) = error("unused")
            override suspend fun refreshAuthStatus(pluginId: String) = error("unused")
            override suspend fun logoutPlugin(pluginId: String) = error("unused")
            override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> = emptyList()
            override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>) = Result.success(0)
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }

        val resolver = AnimatedArtworkResolver(
            sourceRegistryProvider = { registry },
            externalHttpFetcher = { null },
            pluginManagerProvider = { fakePluginManager },
        )

        val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)
        val albHome = Album(id = "a1", serverId = navHome, title = "1989", displayArtist = "Taylor Swift")
        val albOffice = Album(id = "a2", serverId = navOffice, title = "Lover", displayArtist = "Taylor Swift")
        val albOther = Album(id = "a3", serverId = otherServer, title = "Midnights", displayArtist = "Taylor Swift")

        // Warm cache for all three servers.
        assertEquals("https://nas.example.com/v1/anim.mp4", resolver.resolve(albHome, emptyList(), prefs, true)?.squareVideoUrl)
        assertEquals("https://nas.example.com/v1/anim.mp4", resolver.resolve(albOffice, emptyList(), prefs, true)?.squareVideoUrl)
        assertEquals("https://other.example.com/static.mp4", resolver.resolve(albOther, emptyList(), prefs, true)?.squareVideoUrl)
        // Second calls hit cache.
        resolver.resolve(albHome, emptyList(), prefs, true)
        resolver.resolve(albOther, emptyList(), prefs, true)
        assertEquals(1, navHomeCalls)
        assertEquals(1, navOfficeCalls)
        assertEquals(1, otherCalls)

        // Same-version hot reload of package weilox.navidrome (updated sha256 + timestamp) invalidates
        // both @home and @office synchronously on resolve(), while preserving weilox.navidrome2@main!
        navVideoUrl = "https://nas.example.com/v2/anim.mp4"
        pluginsFlow.value = persistentListOf(
            pluginNavHomeV1.copy(contentSha256 = "sha-v2", updatedAtEpochMs = 2_000L),
            pluginNavOfficeV1.copy(contentSha256 = "sha-v2", updatedAtEpochMs = 2_000L),
            pluginOtherV1,
        )
        assertEquals("https://nas.example.com/v2/anim.mp4", resolver.resolve(albHome, emptyList(), prefs, true)?.squareVideoUrl)
        assertEquals("https://nas.example.com/v2/anim.mp4", resolver.resolve(albOffice, emptyList(), prefs, true)?.squareVideoUrl)
        assertEquals("https://other.example.com/static.mp4", resolver.resolve(albOther, emptyList(), prefs, true)?.squareVideoUrl)
        assertEquals(2, navHomeCalls)
        assertEquals(2, navOfficeCalls)
        assertEquals("Unrelated plugin cache must remain intact", 1, otherCalls)

        // Explicit package invalidation respects package boundary (weilox.navidrome != weilox.navidrome2).
        val evictedByPkg = resolver.invalidateForPluginPackage("weilox.navidrome")
        assertEquals(2, evictedByPkg)
        assertEquals("https://other.example.com/static.mp4", resolver.resolve(albOther, emptyList(), prefs, true)?.squareVideoUrl)
        assertEquals(1, otherCalls)

        // Re-warm @home, then uninstall it -> reactive reconcile evicts its cache entry.
        resolver.resolve(albHome, emptyList(), prefs, true)
        assertEquals(3, navHomeCalls)
        val evictedOnUninstall = resolver.reconcileInstalledPlugins(listOf(pluginNavOfficeV1.copy(contentSha256 = "sha-v2", updatedAtEpochMs = 2_000L), pluginOtherV1))
        assertEquals(1, evictedOnUninstall)
        // Explicit server invalidation evicts only that server.
        assertEquals(1, resolver.invalidateForServer(otherServer))
        resolver.resolve(albOther, emptyList(), prefs, true)
        assertEquals(2, otherCalls)
    }

    @Test
    fun `feathered frozen frame stop curve matches native TextureView feather stops`() {
        assertEquals(
            FeatheredAnimatedArtworkView.FEATHER_STOP_FRACTIONS.size,
            FeatheredAnimatedArtworkView.FEATHER_STOP_ALPHAS.size,
        )
        assertEquals(0f, FeatheredAnimatedArtworkView.FEATHER_STOP_FRACTIONS.first(), 1e-4f)
        assertEquals(1f, FeatheredAnimatedArtworkView.FEATHER_STOP_FRACTIONS.last(), 1e-4f)
        assertEquals(1f, FeatheredAnimatedArtworkView.FEATHER_STOP_ALPHAS.first(), 1e-4f)
        assertEquals(0f, FeatheredAnimatedArtworkView.FEATHER_STOP_ALPHAS.last(), 1e-4f)
        for (i in 1 until FeatheredAnimatedArtworkView.FEATHER_STOP_ALPHAS.size) {
            assertTrue(
                "Feather alpha must decrease monotonically",
                FeatheredAnimatedArtworkView.FEATHER_STOP_ALPHAS[i] <= FeatheredAnimatedArtworkView.FEATHER_STOP_ALPHAS[i - 1],
            )
        }
    }

    @Test
    fun `inverted DstOut feather stops match native DstIn curve and lerpRect interpolates endpoints cleanly`() {
        val stops = buildInvertedFeatherStops(FeatheredAnimatedArtworkView.DEFAULT_FEATHER_BOTTOM_FRACTION)
        assertEquals(FeatheredAnimatedArtworkView.FEATHER_STOP_FRACTIONS.size + 1, stops.size)
        assertEquals(0f, stops[0].first, 1e-5f)
        assertEquals(0f, stops[0].second.alpha, 1e-5f)
        for (i in FeatheredAnimatedArtworkView.FEATHER_STOP_ALPHAS.indices) {
            val expectedEraseAlpha = 1f - FeatheredAnimatedArtworkView.FEATHER_STOP_ALPHAS[i]
            assertEquals(
                "DstOut stop $i must invert DstIn alpha 1:1",
                expectedEraseAlpha,
                stops[i + 1].second.alpha,
                0.002f,
            )
            if (i > 0) {
                assertTrue(
                    "DstOut erase alpha must be monotonically non-decreasing",
                    stops[i + 1].second.alpha >= stops[i].second.alpha - 1e-5f,
                )
            }
        }

        val start = androidx.compose.ui.geometry.Rect(0f, 0f, 1080f, 1300f)
        val end = androidx.compose.ui.geometry.Rect(84f, 210f, 258f, 384f)
        assertEquals(start, lerpRect(start, end, 0f))
        assertEquals(end, lerpRect(start, end, 1f))
        val mid = lerpRect(start, end, 0.5f)
        assertEquals(42f, mid.left, 1e-4f)
        assertEquals(105f, mid.top, 1e-4f)
        assertEquals(669f, mid.right, 1e-4f)
        assertEquals(842f, mid.bottom, 1e-4f)

        val holder = NowPlayingAnimatedFrameHolder()
        val heroRect = androidx.compose.ui.geometry.Rect(60f, 220f, 1020f, 1180f)
        holder.heroArtworkRect = heroRect
        assertNull(holder.frameFor("srv:a:player"))
        holder.clearFrame()
        assertEquals("Clearing frame on track skip must preserve measured heroArtworkRect", heroRect, holder.heroArtworkRect)
    }

    @Test
    fun `warm cache persists metadata margins strips headers honors no-store gates disk cache and evicts on plugin hot reload`() = runTest {
        val cacheDir = tempFolder.newFolder("warm_cache_root")
        val cachedRemoteUrls = mutableSetOf("https://nas.example.com/1989.mp4")
        val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)
        val homeServer = ServerId("plugin:weilox.navidrome@home")
        val officeServer = ServerId("plugin:weilox.navidrome@office")

        val pluginHomeV1 = InstalledPlugin(
            pluginId = "weilox.navidrome@home", serverId = homeServer, name = "Home",
            version = "1.0.0", contentSha256 = "sha-v1", updatedAtEpochMs = 100L,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsAnimatedArtwork = true),
            packageId = "weilox.navidrome", instanceId = "home",
        )
        val pluginOfficeV1 = InstalledPlugin(
            pluginId = "weilox.navidrome@office", serverId = officeServer, name = "Office",
            version = "1.0.0", contentSha256 = "sha-off", updatedAtEpochMs = 100L,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsAnimatedArtwork = true),
            packageId = "weilox.navidrome", instanceId = "office",
        )

        val albumHome = Album(id = "alb_1989", serverId = homeServer, title = "1989", displayArtist = "Taylor Swift")
        val albumOffice = Album(id = "alb_1989", serverId = officeServer, title = "1989", displayArtist = "Taylor Swift")
        val songTrack1 = Song(id = "s1", serverId = homeServer, albumId = "alb_1989", title = "T1", displayArtist = "Taylor Swift", path = "Taylor/1989/01.flac")
        val songTrack2 = Song(id = "s2", serverId = homeServer, albumId = "alb_1989", title = "T2", displayArtist = "Taylor Swift", path = "Taylor/1989/02.flac")

        // Canonical key is identical across different plugin song tracks and isolated across instances
        assertEquals(
            AnimatedArtworkWarmCache.buildCacheKey(albumHome, listOf(songTrack1), prefs),
            AnimatedArtworkWarmCache.buildCacheKey(albumHome, listOf(songTrack2), prefs),
        )
        assertFalse(
            AnimatedArtworkWarmCache.buildCacheKey(albumHome, emptyList(), prefs) ==
                AnimatedArtworkWarmCache.buildCacheKey(albumOffice, emptyList(), prefs),
        )

        val warm1 = AnimatedArtworkWarmCache(
            cacheRootDir = cacheDir,
            isVideoDiskCached = { it in cachedRemoteUrls },
            persistAsync = false,
        )
        warm1.reconcileInstalledPlugins(listOf(pluginHomeV1, pluginOfficeV1))

        val secretSpec = PluginAnimatedArtworkSpec(
            squareVideoUrl = "https://nas.example.com/1989.mp4",
            mimeType = "video/mp4",
            headers = mapOf("Authorization" to "Bearer top-secret-token"),
            sourceKind = AnimatedArtworkSourceKind.NATIVE_SERVER,
        )
        val margins = com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins(0.0395f, 0f)
        warm1.recordWarmArtwork(
            album = albumHome, songs = listOf(songTrack1), prefs = prefs, spec = secretSpec,
            capturedBitmap = null, explicitEdgeMargins = margins,
            pluginRevisionKey = AnimatedArtworkWarmCache.formatPluginRevisionKey(pluginHomeV1),
        )

        // no-store remote asset writes ZERO disk entries
        val noStoreAlbum = Album(id = "alb_nostore", serverId = officeServer, title = "Private", displayArtist = "Artist")
        val noStoreSpec = PluginAnimatedArtworkSpec(
            squareVideoUrl = "https://cdn.example.com/ephemeral.mp4",
            cacheControl = "no-store",
            sourceKind = AnimatedArtworkSourceKind.PLUGIN_EXTERNAL,
        )
        warm1.recordWarmArtwork(album = noStoreAlbum, songs = emptyList(), prefs = prefs, spec = noStoreSpec, capturedBitmap = null)

        val indexFile = File(cacheDir, AnimatedArtworkWarmCache.INDEX_FILE_NAME)
        assertTrue(indexFile.isFile)
        val rawJson = indexFile.readText()
        assertFalse("HTTP auth headers must NEVER persist to disk", rawJson.contains("top-secret-token"))
        assertFalse("no-store remote asset must NEVER persist to disk", rawJson.contains("ephemeral.mp4"))
        assertTrue(rawJson.toByteArray(Charsets.UTF_8).size <= AnimatedArtworkWarmCache.MAX_INDEX_JSON_BYTES)

        // Simulated cold restart: new WarmCache instance reads metadata_index_v1.json from disk
        val warmColdRestart = AnimatedArtworkWarmCache(
            cacheRootDir = cacheDir,
            isVideoDiskCached = { it in cachedRemoteUrls },
            persistAsync = false,
        )
        val hit = warmColdRestart.lookupCachedSync(albumHome, listOf(songTrack2), prefs)
        assertNotNull("Cached remote MP4 should hit synchronously on Frame 0 after cold restart", hit)
        assertEquals(0.0395f, hit!!.edgeMargins.trimTopFraction, 1e-4f)
        assertTrue(hit.spec.headers.isEmpty())
        assertNull("Multi-instance isolation: office instance must not see home entry", warmColdRestart.lookupCachedSync(albumOffice, emptyList(), prefs))
        assertNull("Disabled prefs must bypass warm cache synchronously", warmColdRestart.lookupCachedSync(albumHome, listOf(songTrack2), prefs.copy(enabled = false)))

        // If SimpleCache evicted the MP4, disk-restored remote entry is NOT Frame-0 eligible
        cachedRemoteUrls.clear()
        assertNull(warmColdRestart.lookupCachedSync(albumHome, listOf(songTrack2), prefs))
        cachedRemoteUrls.add("https://nas.example.com/1989.mp4")

        // Plugin hot-reload across restart (updated sha256) evicts stale disk entry immediately
        val evicted = warmColdRestart.reconcileInstalledPlugins(
            listOf(pluginHomeV1.copy(contentSha256 = "sha-v2", updatedAtEpochMs = 200L), pluginOfficeV1),
        )
        assertEquals(1, evicted)
        assertNull(warmColdRestart.lookupCachedSync(albumHome, listOf(songTrack2), prefs))

        // Local sidecar persists & restores cleanly without SimpleCache
        val sidecarDir = tempFolder.newFolder("LocalSidecarAlbum")
        val sidecarFile = File(sidecarDir, "animated_cover.mp4").apply { writeBytes(ByteArray(32)) }
        val trackFile = File(sidecarDir, "01.flac").apply { writeBytes(ByteArray(16)) }
        val localAlbum = Album(id = "loc_1", serverId = ServerId("${ServerId.LOCAL_PREFIX}1"), title = "Local", displayArtist = "Artist")
        val localSong = Song(id = "ls1", serverId = localAlbum.serverId, albumId = localAlbum.id, title = "T1", displayArtist = "Artist", path = trackFile.absolutePath)
        val localSpec = PluginAnimatedArtworkSpec(
            squareVideoUrl = sidecarFile.toURI().toString(),
            mimeType = "video/mp4",
            cacheControl = "no-store",
            sourceKind = AnimatedArtworkSourceKind.LOCAL_SIDECAR,
        )
        warmColdRestart.recordWarmArtwork(localAlbum, listOf(localSong), prefs, localSpec, capturedBitmap = null)
        val warmLocalRestart = AnimatedArtworkWarmCache(cacheRootDir = cacheDir, isVideoDiskCached = { false }, persistAsync = false)
        assertNotNull("LOCAL_SIDECAR restores on Frame 0 even with empty SimpleCache", warmLocalRestart.lookupCachedSync(localAlbum, emptyList(), prefs))

        // Resolver wired with warmCache exposes peekCachedSync (with includePoster = false skipping disk decode) and propagates server invalidation
        var decodeCount = 0
        val posterCheckDir = File(cacheDir, AnimatedArtworkWarmCache.POSTERS_DIR_NAME).apply { mkdirs() }
        val localKey = AnimatedArtworkWarmCache.buildCacheKey(localAlbum, listOf(localSong), prefs)
        val fakePosterHash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(localKey.toByteArray(Charsets.UTF_8)).take(8).joinToString("") { "%02x".format(it) }
        File(posterCheckDir, "$fakePosterHash.jpg").writeBytes(byteArrayOf(1, 2, 3))
        // Re-save index with explicit posterHash via raw JSON to exercise includePoster = false vs true cleanly
        val indexText = File(cacheDir, AnimatedArtworkWarmCache.INDEX_FILE_NAME).readText()
        File(cacheDir, AnimatedArtworkWarmCache.INDEX_FILE_NAME).writeText(
            indexText.replace("\"key\":\"$localKey\"", "\"key\":\"$localKey\",\"posterHash\":\"$fakePosterHash\""),
        )
        val warmWithDecoderProbe = AnimatedArtworkWarmCache(
            cacheRootDir = cacheDir,
            isVideoDiskCached = { false },
            bitmapDecoder = { decodeCount++; null },
            persistAsync = false,
        )
        val wiredResolver = AnimatedArtworkResolver(
            sourceRegistryProvider = { null },
            externalHttpFetcher = { null },
            warmCache = warmWithDecoderProbe,
        )
        assertNotNull(wiredResolver.peekCachedSync(localAlbum, emptyList(), prefs, includePoster = false))
        assertEquals("includePoster = false must NEVER invoke disk JPEG decoder", 0, decodeCount)
        assertNotNull(wiredResolver.peekCachedSync(localAlbum, emptyList(), prefs, includePoster = true))
        assertEquals(1, decodeCount)

        // Metadata update with capturedBitmap = null preserves existing posterHash on disk
        warmWithDecoderProbe.recordWarmArtwork(localAlbum, listOf(localSong), prefs, localSpec, capturedBitmap = null)
        assertTrue(File(cacheDir, AnimatedArtworkWarmCache.INDEX_FILE_NAME).readText().contains(fakePosterHash))

        assertEquals(1, wiredResolver.invalidateForServer(localAlbum.serverId))
        assertNull(wiredResolver.peekCachedSync(localAlbum, emptyList(), prefs))
    }

    @Suppress("DEPRECATION")
    @Test
    fun `memory trim policy clears warm cache RAM posters on MODERATE COMPLETE and onLowMemory while preserving disk index and posters`() {
        assertFalse(shouldTrimAnimatedArtworkWarmRamCache(AppMemoryTrimPolicy.planForTrimLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)))
        assertFalse(shouldTrimAnimatedArtworkWarmRamCache(AppMemoryTrimPolicy.planForTrimLevel(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)))
        assertFalse(shouldTrimAnimatedArtworkWarmRamCache(AppMemoryTrimPolicy.planForTrimLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)))
        assertFalse(shouldTrimAnimatedArtworkWarmRamCache(AppMemoryTrimPolicy.planForTrimLevel(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)))
        assertTrue(shouldTrimAnimatedArtworkWarmRamCache(AppMemoryTrimPolicy.planForTrimLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)))
        assertTrue(shouldTrimAnimatedArtworkWarmRamCache(AppMemoryTrimPolicy.planForTrimLevel(ComponentCallbacks2.TRIM_MEMORY_MODERATE)))
        assertTrue(shouldTrimAnimatedArtworkWarmRamCache(AppMemoryTrimPolicy.planForTrimLevel(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)))
        assertTrue(shouldTrimAnimatedArtworkWarmRamCache(AppMemoryTrimPolicy.planForLowMemory()))

        val cacheDir = tempFolder.newFolder("warm_trim_root")
        val sidecarDir = tempFolder.newFolder("WarmTrimLocalAlbum")
        val sidecarFile = File(sidecarDir, "animated_cover.mp4").apply { writeBytes(ByteArray(32)) }
        val trackFile = File(sidecarDir, "01.flac").apply { writeBytes(ByteArray(16)) }
        val localAlbum = Album(id = "loc_trim", serverId = ServerId("${ServerId.LOCAL_PREFIX}1"), title = "Trim", displayArtist = "Artist")
        val localSong = Song(id = "lt1", serverId = localAlbum.serverId, albumId = localAlbum.id, title = "T1", displayArtist = "Artist", path = trackFile.absolutePath)
        val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)
        val spec = PluginAnimatedArtworkSpec(
            squareVideoUrl = sidecarFile.toURI().toString(),
            mimeType = "video/mp4",
            cacheControl = "no-store",
            sourceKind = AnimatedArtworkSourceKind.LOCAL_SIDECAR,
        )
        val stubImage = object : ImageBitmap {
            override val width: Int = 16
            override val height: Int = 16
            override val config = androidx.compose.ui.graphics.ImageBitmapConfig.Argb8888
            override val colorSpace = androidx.compose.ui.graphics.colorspace.ColorSpaces.Srgb
            override val hasAlpha: Boolean = true
            override fun readPixels(buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int) = Unit
            override fun prepareToDraw() = Unit
        }
        var decodeCalls = 0
        val warm = AnimatedArtworkWarmCache(
            cacheRootDir = cacheDir,
            isVideoDiskCached = { false },
            bitmapDecoder = { decodeCalls++; stubImage },
            persistAsync = false,
        )
        warm.recordWarmArtwork(localAlbum, listOf(localSong), prefs, spec, capturedBitmap = null)
        val key = AnimatedArtworkWarmCache.buildCacheKey(localAlbum, listOf(localSong), prefs)
        val hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8)).take(8).joinToString("") { "%02x".format(it) }
        val posterFile = File(File(cacheDir, AnimatedArtworkWarmCache.POSTERS_DIR_NAME).apply { mkdirs() }, "$hash.jpg")
            .apply { writeBytes(byteArrayOf(7, 8, 9)) }
        val indexFile = File(cacheDir, AnimatedArtworkWarmCache.INDEX_FILE_NAME)
        indexFile.writeText(indexFile.readText().replace("\"key\":\"$key\"", "\"key\":\"$key\",\"posterHash\":\"$hash\""))

        // Fresh instance loads index + decodes poster once into RAM LRU; second lookup hits RAM (0 extra decodes)
        val warmReloaded = AnimatedArtworkWarmCache(
            cacheRootDir = cacheDir,
            isVideoDiskCached = { false },
            bitmapDecoder = { decodeCalls++; stubImage },
            persistAsync = false,
        )
        assertNotNull(warmReloaded.lookupCachedSync(localAlbum, listOf(localSong), prefs, includePoster = true)?.posterBitmap)
        assertEquals(1, decodeCalls)
        assertNotNull(warmReloaded.lookupCachedSync(localAlbum, listOf(localSong), prefs, includePoster = true)?.posterBitmap)
        assertEquals("Second lookup should hit RAM LRU without disk decode", 1, decodeCalls)

        // trimMemory() evicts RAM LRU ONLY while preserving disk index and poster JPEG
        warmReloaded.trimMemory()
        assertTrue("Disk metadata_index_v1.json must remain intact after trimMemory", indexFile.isFile)
        assertTrue("Disk poster file must remain intact after trimMemory", posterFile.isFile)
        assertNotNull(warmReloaded.lookupCachedSync(localAlbum, listOf(localSong), prefs, includePoster = true)?.posterBitmap)
        assertEquals("Lookup after trimMemory must re-decode cleanly from preserved disk poster", 2, decodeCalls)
    }

    @Test
    fun `player collapse and re-expand while audio paused keeps full-bleed visualActive true with zero active decoders`() {
        val baseInput = com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkEligibilityInput(
            featureEnabled = true,
            reduceMotionEnabled = false,
            isAppForeground = true,
            isScreenInteractive = true,
            wifiOnlyEnabled = true,
            isWifiConnected = true,
            nowPlayingExpanded = true,
            nowPlayingHasAsset = true,
            nowPlayingIsRemoteAsset = true,
            nowPlayingIsDiskCached = true,
            nowPlayingAudioPlaying = false,
            nowPlayingSubViewBlocking = false,
        )

        // 1. Paused in-place on NowPlaying -> activeDecoders=0, pauseReason=audio_paused, preserveVisualOnPause=true
        val pausedExpandedDecision = com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy.evaluate(baseInput)
        assertEquals(0, pausedExpandedDecision.activeDecoderCount)
        assertEquals(com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED, pausedExpandedDecision.pauseReason)
        assertTrue(
            shouldPreserveAnimatedVisualOnPause(
                owner = AnimatedArtworkOwner.PLAYER,
                prefsEnabled = true,
                reduceMotion = false,
                hasPlayableAsset = true,
                hasCurrentDecoderError = false,
                pauseReason = pausedExpandedDecision.pauseReason,
            ),
        )

        // 2. Collapse NowPlaying to MiniPlayer while paused (isVisible=false) -> preserveVisualOnPause STAYS true, decoders=0
        val collapsedDecision = com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy.evaluate(
            baseInput.copy(nowPlayingExpanded = false),
        )
        assertEquals(0, collapsedDecision.activeDecoderCount)
        val preserveDuringCollapse = shouldPreserveAnimatedVisualOnPause(
            owner = AnimatedArtworkOwner.PLAYER,
            prefsEnabled = true,
            reduceMotion = false,
            hasPlayableAsset = true,
            hasCurrentDecoderError = false,
            pauseReason = collapsedDecision.pauseReason,
        )
        assertTrue("PLAYER must preserve visual hold across collapse (isVisible=false) while paused", preserveDuringCollapse)

        // Simulate Frame-0 re-expand mount while isExpanded is still false, then Frame-1 isExpanded=true while STILL paused
        var transition = com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath.beginCachedRequest(
            previous = com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionState(),
            requestKey = "plugin:alb_reexpand:player",
            isEligible = false,
            pageTransitionSettled = false,
        )
        transition = com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath.onPageTransitionSettled(
            state = transition,
            settled = false,
            preserveActivePlayback = true,
        )
        transition = com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath.onEligibilityChanged(
            state = transition,
            isEligible = false,
            preserveVisualState = preserveDuringCollapse,
        )
        assertEquals(com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionPhase.PLAYING, transition.phase)
        assertEquals(1f, transition.handoffProgress, 1e-4f)
        assertEquals(1f, transition.targetHandoffProgress, 1e-4f)

        // 3. Re-expand settles while STILL paused -> visualDynamicActive=true, activeDecoders=0, pauseReason=audio_paused
        transition = com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath.onPageTransitionSettled(
            state = transition,
            settled = true,
            preserveActivePlayback = true,
        )
        val visualActive = transition.hasAsset &&
            (transition.phase == com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionPhase.HANDOFF ||
                transition.phase == com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionPhase.PLAYING)
        assertTrue(visualActive)
        val reconciled = com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy.reconcilePublishedState(
            owner = AnimatedArtworkOwner.PLAYER,
            requestedPhase = AnimatedArtworkPlaybackPhase.PLAYING,
            isOwnerEligible = false,
            isDecoding = false,
            hasAttachedSurface = true,
            hasFirstFrame = false,
            hasError = false,
            hasAsset = true,
            pauseReason = pausedExpandedDecision.pauseReason,
        )
        assertEquals(0, reconciled.activeDecoders)
        assertEquals(AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK, reconciled.phase)
        assertEquals(com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED, reconciled.pauseReason)
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = reconciled.owner,
            phase = reconciled.phase,
            activeDecoders = reconciled.activeDecoders,
            firstFrameRendered = reconciled.firstFrameRendered,
            pauseReason = reconciled.pauseReason,
            cacheHit = true,
            visualDynamicActive = visualActive,
        )
        val snap = AnimatedArtworkDiagnosticsBridge.snapshot()
        assertTrue(snap.visualDynamicActive)
        assertTrue(snap.cacheHit)
        assertEquals(0, snap.activeDecoders)
        assertEquals(com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED, snap.lastPauseReason)

        // 4. Recovery guard: if transition was in PAUSED_FALLBACK on re-expand while paused, shouldRestorePausedPlayerHeldVisual triggers
        assertTrue(
            shouldRestorePausedPlayerHeldVisual(
                owner = AnimatedArtworkOwner.PLAYER,
                isVisible = true,
                effectiveOwnerEligible = false,
                preserveVisualOnPause = true,
                hasAsset = true,
                isCachedHit = true,
                hasCachedPoster = true,
                transitionPhase = com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionPhase.PAUSED_FALLBACK,
                handoffProgress = 0f,
            ),
        )
        // Cold uncached track while paused (IDLE, no cache, no poster) must NOT snap to blank 1f
        assertFalse(
            shouldRestorePausedPlayerHeldVisual(
                owner = AnimatedArtworkOwner.PLAYER,
                isVisible = true,
                effectiveOwnerEligible = false,
                preserveVisualOnPause = true,
                hasAsset = true,
                isCachedHit = false,
                hasCachedPoster = false,
                transitionPhase = com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionPhase.IDLE,
                handoffProgress = 0f,
            ),
        )
        // Wi-Fi-only block, Reduce Motion, disabled setting, or decoder error still disallow preserving visual
        assertFalse(shouldPreserveAnimatedVisualOnPause(AnimatedArtworkOwner.PLAYER, true, false, true, false, com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy.REASON_WIFI_ONLY_BLOCKED))
        assertFalse(shouldPreserveAnimatedVisualOnPause(AnimatedArtworkOwner.PLAYER, false, false, true, false, null))
        assertFalse(shouldPreserveAnimatedVisualOnPause(AnimatedArtworkOwner.PLAYER, true, true, true, false, null))
        assertFalse(shouldPreserveAnimatedVisualOnPause(AnimatedArtworkOwner.PLAYER, true, false, true, true, null))
    }

    @Test
    fun `live handoff slot registers looks up cleans up token-safely and prefers live album frame in dynamic snapshot`() {
        val slot = AnimatedArtworkLiveHandoffSlot()
        val tokenA = Any()
        val tokenB = Any()
        val server = ServerId("plugin:weilox.navidrome@home")
        val albumA = Album(id = "alb_sos", serverId = server, title = "SOS", displayArtist = "SZA")
        val songA = Song(id = "song_sos_1", serverId = server, albumId = "alb_sos", title = "Kill Bill", displayArtist = "SZA")
        val albumB = Album(id = "alb_ctrl", serverId = server, title = "Ctrl", displayArtist = "SZA")
        val keyA = buildAnimatedArtworkAlbumKey(albumA)
        val keyB = buildAnimatedArtworkAlbumKey(albumB)
        assertEquals(keyA, buildAnimatedArtworkAlbumKey(songA))

        fun stubImage(w: Int, h: Int): ImageBitmap = object : ImageBitmap {
            override val width: Int = w
            override val height: Int = h
            override val config = androidx.compose.ui.graphics.ImageBitmapConfig.Argb8888
            override val colorSpace = androidx.compose.ui.graphics.colorspace.ColorSpaces.Srgb
            override val hasAlpha: Boolean = true
            override fun readPixels(buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int) = Unit
            override fun prepareToDraw() = Unit
        }
        val liveFrameA = stubImage(540, 720)
        val warmFrameA = stubImage(480, 640)
        val liveEdge = AnimatedArtworkEdgeSample(
            contentBounds = ArtworkContentBounds(0, 0, 540, 720),
            topEdgeColor = Color(0xFF0A2444), bottomEdgeColor = Color(0xFF0D2E54),
            bottomLeftColor = Color(0xFF0D2E54), bottomRightColor = Color(0xFF0D2E54),
            leftEdgeColor = Color(0xFF0D2E54), rightEdgeColor = Color(0xFF0D2E54),
            overallMoodColor = Color(0xFF0D2E54),
            hasHorizontalHueSplit = false, isAchromatic = false, bottomLuminance = 0.03f,
        )
        val fallbackStaticEdge = AnimatedArtworkEdgeSample(
            contentBounds = ArtworkContentBounds(0, 0, 64, 64),
            topEdgeColor = Color(0xFF602020), bottomEdgeColor = Color(0xFF602020),
            bottomLeftColor = Color(0xFF602020), bottomRightColor = Color(0xFF602020),
            leftEdgeColor = Color(0xFF602020), rightEdgeColor = Color(0xFF602020),
            overallMoodColor = Color(0xFF602020),
            hasHorizontalHueSplit = false, isAchromatic = false, bottomLuminance = 0.05f,
        )
        val liveMargins = VideoEdgeMargins(trimTopFraction = 0.04f, trimBottomFraction = 0.02f)

        var frameCalls = 0
        slot.register(
            token = tokenA, albumKey = keyA, mediaUrl = "https://cdn.example.com/sos-3x4.mp4",
            frameProvider = { frameCalls++; liveFrameA },
            edgeSample = liveEdge, edgeMargins = liveMargins, videoAspectRatio = 0.75f,
        )
        assertTrue(slot.matchesAlbumOrMedia(keyA))
        assertFalse(
            "Non-blank mismatched albumKey MUST NOT bypass identity match via shared mediaUrl",
            slot.matchesAlbumOrMedia(albumKey = "other:id", mediaUrl = "https://cdn.example.com/sos-3x4.mp4"),
        )
        assertNull(
            "peekFor MUST reject mismatched non-blank albumKey even when mediaUrl matches",
            slot.peekFor(albumKey = "other:id", mediaUrl = "https://cdn.example.com/sos-3x4.mp4"),
        )
        assertTrue(
            "Null/blank albumKey may still fall back to mediaUrl lookup",
            slot.matchesAlbumOrMedia(albumKey = null, mediaUrl = "https://cdn.example.com/sos-3x4.mp4"),
        )
        assertFalse(slot.matchesAlbumOrMedia(keyB))
        assertNull(slot.peekFor(keyB))

        val hitA = slot.peekFor(keyA, captureFrame = true)
        assertNotNull(hitA)
        assertEquals(1, frameCalls)
        assertTrue(hitA!!.frameBitmap === liveFrameA)
        assertEquals(liveEdge, hitA.edgeSample)
        assertEquals(liveMargins, hitA.edgeMargins)
        assertEquals(0.75f, hitA.videoAspectRatio!!, 1e-4f)

        // Snapshot combiner rejects liveHit when expectedAlbumKey does not match liveHit.albumKey
        assertNull(
            "Mismatched expectedAlbumKey must drop stale live handoff payload",
            buildDynamicArtworkSnapshotFromSources(
                liveHit = hitA,
                warmHit = null,
                fallbackEdgeSample = fallbackStaticEdge,
                viewportAspectRatio = 0.45f,
                expectedAlbumKey = keyB,
            ),
        )

        // Snapshot combiner prefers live AlbumDetail frame + edge over warm cache and computes stage-anchored meltSpec
        val warmHit = WarmCachedArtwork(
            cacheKey = "warm:sos",
            spec = PluginAnimatedArtworkSpec(tallVideoUrl = "https://cdn.example.com/sos-3x4.mp4", aspectRatio = 0.75f),
            edgeSample = null,
            edgeMargins = VideoEdgeMargins(),
            posterBitmap = warmFrameA,
        )
        val combinedFromLive = buildDynamicArtworkSnapshotFromSources(
            liveHit = hitA, warmHit = warmHit, fallbackEdgeSample = fallbackStaticEdge, viewportAspectRatio = 0.45f,
        )
        assertNotNull(combinedFromLive)
        assertTrue(combinedFromLive!!.isActive)
        assertTrue("Live AlbumDetail frame must take priority over warm cache", combinedFromLive.posterBitmap === liveFrameA)
        assertEquals(liveMargins, combinedFromLive.edgeMargins)
        val expectedStage = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(0.75f, 0.45f, isNowPlaying = true)
        assertEquals(
            AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(liveEdge, stageFraction = expectedStage),
            combinedFromLive.meltSpec,
        )

        // When live misses, falls back to warm cache + fallback static edge sample
        val combinedFromWarm = buildDynamicArtworkSnapshotFromSources(
            liveHit = null, warmHit = warmHit, fallbackEdgeSample = fallbackStaticEdge, viewportAspectRatio = 0.45f,
        )
        assertNotNull(combinedFromWarm)
        assertTrue(combinedFromWarm!!.isActive)
        assertTrue(combinedFromWarm.posterBitmap === warmFrameA)
        assertEquals(
            AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(fallbackStaticEdge, stageFraction = expectedStage),
            combinedFromWarm.meltSpec,
        )

        // Static-only track (neither live nor warm) returns null
        assertNull(buildDynamicArtworkSnapshotFromSources(null, null, fallbackStaticEdge, 0.45f))

        // Token-safe cleanup: registering Album B then disposing stale Album A token must NOT wipe Album B
        slot.register(
            token = tokenB, albumKey = keyB, mediaUrl = "https://cdn.example.com/ctrl.mp4",
            frameProvider = { warmFrameA }, edgeSample = fallbackStaticEdge, videoAspectRatio = 0.75f,
        )
        slot.unregister(tokenA)
        assertTrue("Late onDispose of previous album must not clear active Album B", slot.matchesAlbumOrMedia(keyB))
        slot.unregister(tokenB)
        assertFalse("Disposing active token must clear handoff slot with zero leak", slot.matchesAlbumOrMedia(keyB))
    }

    @Test
    fun `WarmArtworkAnalysisResult crops 3x4 video black bars and extracts real video bottom edge color`() {
        val width = 60
        val height = 80 // exact 3:4 video frame
        val pixels = IntArray(width * height)
        val blackBarArgb = 0xFF000000.toInt()
        val upperSkyArgb = 0xFFD8DCE0.toInt()
        val deepSeaBlueArgb = 0xFF0F3B78.toInt()

        for (y in 0 until height) {
            val rowColor = when {
                y < 6 || y >= height - 6 -> blackBarArgb // baked letterbox bars (7.5% top + 7.5% bottom)
                y < height - 20 -> upperSkyArgb
                else -> deepSeaBlueArgb // real 3:4 video bottom edge
            }
            val rowOffset = y * width
            for (x in 0 until width) pixels[rowOffset + x] = rowColor
        }

        val result = analyzeVideoFramePixels(pixels, width, height)
        assertTrue("Baked black bars must be detected into edgeMargins", result.edgeMargins.hasTrim)
        assertTrue(result.edgeMargins.trimTopFraction > 0.05f)
        assertTrue(result.edgeMargins.trimBottomFraction > 0.05f)
        val sample = result.videoEdgeSample
        assertNotNull("3:4 video frame analysis must extract real videoEdgeSample", sample)
        val sampledHct = HctColorMath.argbToHct(sample!!.bottomEdgeColor.toArgb())
        val expectedHct = HctColorMath.argbToHct(deepSeaBlueArgb)
        assertTrue(
            "Sampled video bottom edge must match deep-sea blue (not black bar or upper sky)",
            HctColorMath.hueDistance(sampledHct.hue, expectedHct.hue) < 12.0 && sampledHct.chroma >= 20.0,
        )
        assertFalse(sample.isAchromatic)
    }

    @Test
    fun `deferred NowPlaying warm capture gates strictly on morph settle plus first live frame and AGSL blur band stays tight`() {
        assertFalse(shouldRunDeferredNowPlayingWarmCapture(isMorphSettled = false, isDecoderFirstFrameLive = false))
        assertFalse(shouldRunDeferredNowPlayingWarmCapture(isMorphSettled = false, isDecoderFirstFrameLive = true))
        assertFalse(shouldRunDeferredNowPlayingWarmCapture(isMorphSettled = true, isDecoderFirstFrameLive = false))
        assertTrue(shouldRunDeferredNowPlayingWarmCapture(isMorphSettled = true, isDecoderFirstFrameLive = true))

        assertTrue(
            "FeatheredAnimatedArtworkView must reuse AnimatedArtworkEdgeSampler SSOT stop fractions",
            FeatheredAnimatedArtworkView.FEATHER_STOP_FRACTIONS === AnimatedArtworkEdgeSampler.FEATHER_STOP_FRACTIONS,
        )
        assertTrue(
            "FeatheredAnimatedArtworkView must reuse AnimatedArtworkEdgeSampler SSOT stop alphas",
            FeatheredAnimatedArtworkView.FEATHER_STOP_ALPHAS === AnimatedArtworkEdgeSampler.FEATHER_STOP_ALPHAS,
        )
        assertEquals(
            0.1804f,
            FeatheredAnimatedArtworkView.computeProgressiveBlurBandFraction(
                AnimatedArtworkEdgeSampler.NOW_PLAYING_FEATHER_BOTTOM_FRACTION,
            ),
            1e-4f,
        )
        assertEquals(
            0.2132f,
            FeatheredAnimatedArtworkView.computeProgressiveBlurBandFraction(
                AnimatedArtworkEdgeSampler.ALBUM_DETAIL_FEATHER_BOTTOM_FRACTION,
            ),
            1e-4f,
        )
        assertEquals(
            0.24f,
            FeatheredAnimatedArtworkView.computeProgressiveBlurBandFraction(0.40f),
            1e-4f,
        )
    }

    @Test
    fun `verified dynamic song check frame-0 playback reconciliation and static cover occlusion eliminate stale cross-album bleed`() {
        val srv1 = ServerId("plugin:demo@home")
        val srv2 = ServerId("plugin:demo@office")
        val dynamicSong = Song(
            id = "song_dyn", serverId = srv1, title = "Dynamic", displayArtist = "Artist A",
            albumId = "alb_dyn", albumTitle = "Dynamic Album", coverArtId = "cov_dyn",
        )
        val staticSong = Song(
            id = "song_static", serverId = srv1, title = "Static", displayArtist = "Artist B",
            albumId = "alb_static", albumTitle = "Static Album", coverArtId = "cov_static",
        )
        val staticMini = MiniPlayerSnapshot(
            songId = staticSong.id, serverId = staticSong.serverId,
            title = staticSong.title, displayArtist = staticSong.displayArtist,
            coverArtId = staticSong.coverArtId, isPlaying = true, isBuffering = false, hasNext = true,
        )

        // 1. Identity verification rejects stale dynamicSong vs staticMini (D2.4 primary guard)
        assertNull(resolveVerifiedDynamicArtworkSong(syncSong = dynamicSong, miniSnapshot = staticMini))
        assertNull(
            resolveVerifiedDynamicArtworkSong(
                syncSong = staticSong.copy(serverId = srv2),
                miniSnapshot = staticMini,
            ),
        )
        assertNull(resolveVerifiedDynamicArtworkSong(syncSong = null, miniSnapshot = staticMini))
        assertNull(resolveVerifiedDynamicArtworkSong(syncSong = staticSong, miniSnapshot = null))
        assertEquals(staticSong, resolveVerifiedDynamicArtworkSong(syncSong = staticSong, miniSnapshot = staticMini))

        // 2. Frame-0 NowPlaying reconciliation prevents flashing stale dynamicSong or stale isPlaying
        val staleCollected = PlaybackUiState(currentSong = dynamicSong, isPlaying = true, positionMs = 0L)
        val freshSync = resolveNowPlayingPlaybackStateSnapshot(
            playbackState = PlaybackUiState(currentSong = staticSong, isPlaying = false, positionMs = 45_000L),
            pluginLibraryState = PluginLibraryState(
                serverId = srv1,
                likedSongIds = kotlinx.collections.immutable.persistentSetOf(staticSong.id),
                hasLoadedLikedSongIds = true,
            ),
        )
        assertEquals(0L, freshSync.positionMs)
        assertTrue(freshSync.currentSong!!.isStarred)
        val reconciledOnMismatch = reconcileNowPlayingFrame0PlaybackState(staleCollected, freshSync)
        assertEquals(staticSong.id, reconciledOnMismatch.currentSong?.id)
        assertFalse(reconciledOnMismatch.isPlaying)

        val synchronizedCollected = freshSync.copy(durationMs = 180_000L)
        assertTrue(reconcileNowPlayingFrame0PlaybackState(synchronizedCollected, freshSync) === synchronizedCollected)

        // 3. Overlay occlusion claims ALBUM pause on Frame 0 of EXPANDING, stays claimed through
        //    the entire COLLAPSING flight (including past p = 0.50f), and releases only when
        //    finalizeCollapseHandoff() sets isVisible = false (preventing mid-collapse MediaCodec stall).
        assertTrue(
            "Frame 0 of expand (isVisible=true, isExpanded=false, EXPANDING) must immediately claim occlusion",
            shouldClaimNowPlayingArtworkOcclusion(
                isVisible = true,
                isExpanded = false,
                morphDirection = MiniPlayerMorphDirection.EXPANDING,
            ),
        )
        assertTrue(
            shouldClaimNowPlayingArtworkOcclusion(
                isVisible = true,
                isExpanded = true,
                morphDirection = MiniPlayerMorphDirection.COLLAPSING,
            ),
        )
        assertTrue(
            "Mid-collapse past p=0.50f (isVisible=true, isExpanded=false, COLLAPSING) must keep occlusion claimed until landing",
            shouldClaimNowPlayingArtworkOcclusion(
                isVisible = true,
                isExpanded = false,
                morphDirection = MiniPlayerMorphDirection.COLLAPSING,
            ),
        )
        assertFalse(
            shouldClaimNowPlayingArtworkOcclusion(
                isVisible = false,
                isExpanded = false,
                morphDirection = MiniPlayerMorphDirection.COLLAPSING,
            ),
        )
        assertFalse(
            shouldClaimNowPlayingArtworkOcclusion(
                isVisible = false,
                isExpanded = false,
                morphDirection = MiniPlayerMorphDirection.EXPANDING,
            ),
        )

        // 4. Ambient fallback priority (0) seeds live cover holder synchronously without downgrading thumbnail/hero
        val holder = NowPlayingLiveCoverPainterHolder()
        val key = "plugin:demo@home:cov_static"
        val ambientPainter = androidx.compose.ui.graphics.painter.ColorPainter(Color.Red)
        val thumbPainter = androidx.compose.ui.graphics.painter.ColorPainter(Color.Green)
        val heroPainter = androidx.compose.ui.graphics.painter.ColorPainter(Color.Blue)
        holder.publish(key, ambientPainter, priority = 0)
        assertTrue(holder.peekPainter(key) === ambientPainter)
        holder.publish(key, thumbPainter, priority = NowPlayingLiveCoverPainterHolder.PRIORITY_THUMBNAIL)
        assertTrue(holder.peekPainter(key) === thumbPainter)
        holder.publish(key, ambientPainter, priority = 0)
        assertTrue("Ambient fallback must never downgrade thumbnail painter", holder.peekPainter(key) === thumbPainter)
        holder.publish(key, heroPainter, priority = NowPlayingLiveCoverPainterHolder.PRIORITY_HERO)
        assertTrue(holder.peekPainter(key) === heroPainter)
    }

    @Test
    fun `paused cached player re-expand immediately triggers shouldRestorePausedPlayerHeldVisual and keeps audio_paused telemetry`() {
        // When owner==PLAYER && isVisible && isCachedHit && !isAudioPlaying, shouldRestorePausedPlayerHeldVisual
        // MUST trigger immediately even if beginCachedRequest already placed transition at PLAYING / 1f.
        assertTrue(
            shouldRestorePausedPlayerHeldVisual(
                owner = AnimatedArtworkOwner.PLAYER,
                isVisible = true,
                effectiveOwnerEligible = false,
                preserveVisualOnPause = true,
                hasAsset = true,
                isCachedHit = true,
                hasCachedPoster = true,
                transitionPhase = com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionPhase.PLAYING,
                handoffProgress = 1f,
                isAudioPlaying = false,
            ),
        )
        // When audio IS playing (e.g. blocked only by lyrics/queue while already at PLAYING / 1f), do not spuriously re-trigger
        assertFalse(
            shouldRestorePausedPlayerHeldVisual(
                owner = AnimatedArtworkOwner.PLAYER,
                isVisible = true,
                effectiveOwnerEligible = false,
                preserveVisualOnPause = true,
                hasAsset = true,
                isCachedHit = true,
                hasCachedPoster = true,
                transitionPhase = com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionPhase.PLAYING,
                handoffProgress = 1f,
                isAudioPlaying = true,
            ),
        )
        // Album owner never triggers player paused-visual restore
        assertFalse(
            shouldRestorePausedPlayerHeldVisual(
                owner = AnimatedArtworkOwner.ALBUM,
                isVisible = true,
                effectiveOwnerEligible = false,
                preserveVisualOnPause = true,
                hasAsset = true,
                isCachedHit = true,
                hasCachedPoster = true,
                transitionPhase = com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionPhase.PLAYING,
                handoffProgress = 1f,
                isAudioPlaying = false,
            ),
        )

        // Simulate paused re-expand telemetry followed by occluded ALBUM no_asset attempt
        AnimatedArtworkDiagnosticsBridge.setNowPlayingExpanded(true)
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.PLAYER,
            phase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
            activeDecoders = 0,
            firstFrameRendered = false,
            pauseReason = AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED,
            cacheHit = true,
            visualDynamicActive = true,
        )
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.ALBUM,
            phase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
            activeDecoders = 0,
            firstFrameRendered = false,
            pauseReason = AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET,
            eventName = "owner_paused",
        )
        val snap = AnimatedArtworkDiagnosticsBridge.snapshot()
        assertEquals(AnimatedArtworkOwner.PLAYER, snap.owner)
        assertEquals(AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK, snap.phase)
        assertEquals(0, snap.activeDecoders)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED, snap.lastPauseReason)
        assertTrue(snap.cacheHit)
        assertTrue(snap.visualDynamicActive)
    }

    @Test
    fun `warm cache persists decoded videoAspectRatio across restarts and deserializes legacy index json without it`() {
        val cacheDir = tempFolder.newFolder("warm_aspect_root")
        val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)
        val server = ServerId("plugin:weilox.navidrome@home")
        val album = Album(id = "alb_aspect", serverId = server, title = "Melodrama", displayArtist = "Lorde")
        val song = Song(id = "s_aspect_1", serverId = server, albumId = album.id, title = "Green Light", displayArtist = "Lorde")
        val videoUrl = "https://nas.example.com/melodrama-3x4.mp4"
        val specWithoutAspect = PluginAnimatedArtworkSpec(
            tallVideoUrl = videoUrl,
            mimeType = "video/mp4",
            aspectRatio = null,
            sourceKind = AnimatedArtworkSourceKind.NATIVE_SERVER,
        )

        // 1. Legacy JSON cache file without "videoAspectRatio" key must deserialize cleanly with videoAspectRatio = null
        val key = AnimatedArtworkWarmCache.buildCacheKey(album, listOf(song), prefs)
        val legacyJson = """{"entries":[{"key":"$key","spec":{"tallVideoUrl":"$videoUrl","mimeType":"video/mp4","sourceKind":"NATIVE_SERVER"},"trimTop":0.02,"lastAccessMs":1234}]}"""
        File(cacheDir, AnimatedArtworkWarmCache.INDEX_FILE_NAME).writeText(legacyJson)

        val warmLegacy = AnimatedArtworkWarmCache(
            cacheRootDir = cacheDir,
            isVideoDiskCached = { it == videoUrl },
            persistAsync = false,
        )
        val legacyHit = warmLegacy.lookupCachedSync(album, listOf(song), prefs, includePoster = false)
        assertNotNull("Legacy metadata_index_v1.json without videoAspectRatio must still hit", legacyHit)
        assertNull("Legacy entry without videoAspectRatio must deserialize as null", legacyHit!!.videoAspectRatio)
        assertEquals(0.02f, legacyHit.edgeMargins.trimTopFraction, 1e-4f)

        // 2. Recording real decoded videoAspectRatio persists it to disk and survives cold restart
        warmLegacy.recordWarmArtwork(
            album = album,
            songs = listOf(song),
            prefs = prefs,
            spec = specWithoutAspect,
            capturedBitmap = null,
            explicitEdgeMargins = VideoEdgeMargins(trimTopFraction = 0.03f, trimBottomFraction = 0.01f),
            videoAspectRatio = 0.748148f,
        )
        val persistedJson = File(cacheDir, AnimatedArtworkWarmCache.INDEX_FILE_NAME).readText()
        assertTrue("Persisted JSON must include decoded videoAspectRatio", persistedJson.contains("\"videoAspectRatio\""))

        // Follow-up update with videoAspectRatio = null (or invalid NaN) must preserve previously persisted ratio
        warmLegacy.recordWarmArtwork(
            album = album,
            songs = listOf(song),
            prefs = prefs,
            spec = specWithoutAspect,
            capturedBitmap = null,
            videoAspectRatio = Float.NaN,
        )

        val warmRestarted = AnimatedArtworkWarmCache(
            cacheRootDir = cacheDir,
            isVideoDiskCached = { it == videoUrl },
            persistAsync = false,
        )
        val restoredHit = warmRestarted.lookupCachedSync(album, listOf(song), prefs, includePoster = false)
        assertNotNull(restoredHit)
        assertEquals(0.748148f, restoredHit!!.videoAspectRatio!!, 1e-5f)

        // 3. Entry recorded with null videoAspectRatio omits the default field (encodeDefaults = false)
        val noAspectDir = tempFolder.newFolder("warm_no_aspect_root")
        val warmNoAspect = AnimatedArtworkWarmCache(
            cacheRootDir = noAspectDir,
            isVideoDiskCached = { it == videoUrl },
            persistAsync = false,
        )
        warmNoAspect.recordWarmArtwork(
            album = album,
            songs = listOf(song),
            prefs = prefs,
            spec = specWithoutAspect,
            capturedBitmap = null,
            videoAspectRatio = null,
        )
        val compactJson = File(noAspectDir, AnimatedArtworkWarmCache.INDEX_FILE_NAME).readText()
        assertFalse("encodeDefaults = false must omit null videoAspectRatio", compactJson.contains("videoAspectRatio"))
    }

    @Test
    fun `playerHandoff takes priority over AlbumDetail liveHandoff and warmHit in snapshot lookup with decoder ratio enrichment`() {
        val server = ServerId("plugin:weilox.navidrome@home")
        val album = Album(id = "alb_prio", serverId = server, title = "SOS", displayArtist = "SZA")
        val song = Song(id = "song_prio_1", serverId = server, albumId = album.id, title = "Kill Bill", displayArtist = "SZA")
        val albumKey = buildAnimatedArtworkAlbumKey(song)
        val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)
        val mediaUrl = "https://cdn.example.com/sos-3x4.mp4"

        fun stubImage(w: Int, h: Int): ImageBitmap = object : ImageBitmap {
            override val width: Int = w
            override val height: Int = h
            override val config = androidx.compose.ui.graphics.ImageBitmapConfig.Argb8888
            override val colorSpace = androidx.compose.ui.graphics.colorspace.ColorSpaces.Srgb
            override val hasAlpha: Boolean = true
            override fun readPixels(buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int) = Unit
            override fun prepareToDraw() = Unit
        }

        val playerStagedFrame = stubImage(405, 540)
        val playerFallbackFrame = stubImage(404, 540)
        val albumDetailFrame = stubImage(400, 534)
        val warmPosterFrame = stubImage(360, 480)

        fun edgeWithColor(argb: Int) = AnimatedArtworkEdgeSample(
            contentBounds = ArtworkContentBounds(0, 0, 540, 720),
            topEdgeColor = Color(argb), bottomEdgeColor = Color(argb),
            bottomLeftColor = Color(argb), bottomRightColor = Color(argb),
            leftEdgeColor = Color(argb), rightEdgeColor = Color(argb),
            overallMoodColor = Color(argb),
            hasHorizontalHueSplit = false, isAchromatic = false, bottomLuminance = 0.04f,
        )

        val playerEdge = edgeWithColor(0xFF0A2444.toInt())
        val albumEdge = edgeWithColor(0xFF205020.toInt())
        val warmEdge = edgeWithColor(0xFF502020.toInt())
        val playerMargins = VideoEdgeMargins(trimTopFraction = 0.045f, trimBottomFraction = 0.015f)
        val albumMargins = VideoEdgeMargins(trimTopFraction = 0.02f, trimBottomFraction = 0f)
        val warmMargins = VideoEdgeMargins(trimTopFraction = 0.01f, trimBottomFraction = 0f)

        val playerSlot = NowPlayingAnimatedArtworkHandoffSlot()
        val albumSlot = AnimatedArtworkLiveHandoffSlot()
        val playerToken = Any()
        val albumToken = Any()

        var albumFrameCaptureCalls = 0
        albumSlot.register(
            token = albumToken,
            albumKey = albumKey,
            mediaUrl = mediaUrl,
            frameProvider = { albumFrameCaptureCalls++; albumDetailFrame },
            edgeSample = albumEdge,
            edgeMargins = albumMargins,
            videoAspectRatio = 0.74f,
        )

        val warmIncludePosterRequests = mutableListOf<Boolean>()
        val warmCacheKey = AnimatedArtworkWarmCache.buildCacheKey(album, listOf(song), prefs)
        val warmEntry = WarmCachedArtwork(
            cacheKey = warmCacheKey,
            spec = PluginAnimatedArtworkSpec(tallVideoUrl = mediaUrl, aspectRatio = 1.0f),
            edgeSample = warmEdge,
            edgeMargins = warmMargins,
            posterBitmap = warmPosterFrame,
            videoAspectRatio = 0.752f, // persisted real decoded ratio differs from spec.aspectRatio (1.0f)
        )

        // 1. Register playerHandoff -> must beat both AlbumDetail liveHandoff and warmHit with 0 AlbumDetail capture & 0 disk poster decode
        var stagedFrameRef: ImageBitmap? = playerFallbackFrame
        playerSlot.register(
            token = playerToken,
            albumKey = albumKey,
            frameBitmap = playerFallbackFrame,
            edgeSample = playerEdge,
            edgeMargins = playerMargins,
            videoAspectRatio = 0.748148f,
            mediaUrl = mediaUrl,
            frameProvider = { stagedFrameRef },
        )
        // Simulate steady-state non-recomposition staged frame refresh
        stagedFrameRef = playerStagedFrame

        val fullWindowAspect = 1080f / 2340f
        val fromPlayer = peekActiveDynamicSnapshotFromSlots(
            song = song,
            prefs = prefs,
            playerHandoff = playerSlot,
            liveHandoff = albumSlot,
            decoderState = AnimatedArtworkDecoderState(
                owner = AnimatedArtworkOwner.PLAYER,
                requestKey = "$albumKey:player",
                videoAspectRatio = 0.75f,
            ),
            warmLookup = { includePoster ->
                warmIncludePosterRequests += includePoster
                if (includePoster) warmEntry else warmEntry.copy(posterBitmap = null)
            },
            viewportAspectRatio = fullWindowAspect,
        )
        assertNotNull(fromPlayer)
        assertTrue("playerHandoff must prefer freshest non-blocking staged frame", fromPlayer!!.posterBitmap === playerStagedFrame)
        assertEquals(0.748148f, fromPlayer.videoAspectRatio!!, 1e-5f)
        assertEquals(playerMargins, fromPlayer.edgeMargins)
        assertEquals("AlbumDetail frameProvider must NOT be invoked when playerHandoff owns frame", 0, albumFrameCaptureCalls)
        assertEquals(listOf(false), warmIncludePosterRequests)
        val expectedPlayerStage = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(0.748148f, fullWindowAspect, isNowPlaying = true)
        assertEquals(
            AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(playerEdge, stageFraction = expectedPlayerStage),
            fromPlayer.meltSpec,
        )

        // 2. When playerHandoff has videoAspectRatio = null, active videoPool.state.value for the same song enriches it
        playerSlot.register(
            token = playerToken,
            albumKey = albumKey,
            frameBitmap = playerFallbackFrame,
            edgeSample = playerEdge,
            edgeMargins = playerMargins,
            videoAspectRatio = null,
            mediaUrl = mediaUrl,
        )
        val enrichedByDecoder = peekActiveDynamicSnapshotFromSlots(
            song = song,
            prefs = prefs,
            playerHandoff = playerSlot,
            liveHandoff = albumSlot,
            decoderState = AnimatedArtworkDecoderState(
                owner = AnimatedArtworkOwner.PLAYER,
                requestKey = "$albumKey:player",
                videoAspectRatio = 0.5625f,
            ),
            warmLookup = { warmEntry.copy(posterBitmap = null) },
            viewportAspectRatio = fullWindowAspect,
        )
        assertNotNull(enrichedByDecoder)
        assertEquals(0.5625f, enrichedByDecoder!!.videoAspectRatio!!, 1e-5f)

        // 3. Token-safe unregister on playerHandoff -> falls back to AlbumDetail liveHandoff
        playerSlot.unregister(Any()) // unrelated token must NOT clear
        assertTrue(playerSlot.matchesAlbumOrMedia(albumKey))
        playerSlot.unregister(playerToken)
        assertFalse(playerSlot.matchesAlbumOrMedia(albumKey))

        val fromAlbum = peekActiveDynamicSnapshotFromSlots(
            song = song,
            prefs = prefs,
            playerHandoff = playerSlot,
            liveHandoff = albumSlot,
            decoderState = AnimatedArtworkDecoderState(),
            warmLookup = { warmEntry },
            viewportAspectRatio = fullWindowAspect,
        )
        assertNotNull(fromAlbum)
        assertTrue("AlbumDetail liveHandoff must win after playerHandoff clears", fromAlbum!!.posterBitmap === albumDetailFrame)
        assertEquals(1, albumFrameCaptureCalls)
        assertEquals(0.74f, fromAlbum.videoAspectRatio!!, 1e-5f)
        assertEquals(albumMargins, fromAlbum.edgeMargins)

        // 4. Clearing AlbumDetail liveHandoff -> falls back to warmHit with persisted real decoded videoAspectRatio (0.752f > spec 1.0f)
        albumSlot.clear()
        val fromWarm = peekActiveDynamicSnapshotFromSlots(
            song = song,
            prefs = prefs,
            playerHandoff = playerSlot,
            liveHandoff = albumSlot,
            decoderState = AnimatedArtworkDecoderState(),
            warmLookup = { warmEntry },
            viewportAspectRatio = fullWindowAspect,
        )
        assertNotNull(fromWarm)
        assertTrue(fromWarm!!.posterBitmap === warmPosterFrame)
        assertEquals("Persisted WarmCachedArtwork.videoAspectRatio must take precedence over spec.aspectRatio", 0.752f, fromWarm.videoAspectRatio!!, 1e-5f)
        assertEquals(warmMargins, fromWarm.edgeMargins)
    }
}
