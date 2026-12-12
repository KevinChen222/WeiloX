package com.amplayer.navidrome.ui.plugin

import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginArtistDetail
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginHostVersionComparator
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginPermissionDiff
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.PluginUpdateAvailability
import com.amplayer.navidrome.core.source.PluginUpdateResult
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.core.source.PluginVariableOption
import com.amplayer.navidrome.core.source.PluginVariableType
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.ui.PLAYLIST_MENU_ACTION_RENAME
import com.amplayer.navidrome.ui.PLAYLIST_TRACK_ACTION_MOVE_DOWN
import com.amplayer.navidrome.ui.PLAYLIST_TRACK_ACTION_MOVE_UP
import com.amplayer.navidrome.ui.PLAYLIST_TRACK_ACTION_REMOVE
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.buildPlaylistContextMenuActions
import com.amplayer.navidrome.ui.buildPlaylistDetailMoreMenuActions
import com.amplayer.navidrome.ui.buildPlaylistTrackLeadingActions
import com.amplayer.navidrome.ui.common.ErrorMessages
import java.io.IOException
import java.lang.reflect.Proxy
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PluginV32UiUpgradeTest {

    private val testDispatcher = StandardTestDispatcher()
    private val pluginServerId = ServerId.forPlugin("demo-source")

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // -------------------------------------------------------------------------
    // 1. Artist Discography Pagination (Full Multi-Page Albums & Songs)
    // -------------------------------------------------------------------------

    @Test
    fun artistPaginationMergesAllPagesWithoutDuplicatesAndStopsAtEnd() {
        val artist = Artist(id = "art-prolific", serverId = pluginServerId, name = "Demo Artist", albumCount = 139)
        fun makeAlbums(range: IntRange): ImmutableList<Album> = range.map { idx ->
            Album(
                id = "alb-$idx",
                serverId = pluginServerId,
                title = if (idx == 107) "Classic Studio Album" else "Release #$idx",
                displayArtist = artist.name,
            )
        }.toImmutableList()

        val initialDetail = PluginArtistDetail(
            artist = artist,
            albums = PluginCatalogPage(items = makeAlbums(1..50), page = 1, isEnd = false),
            albumsIsEnd = false,
            albumsNextPage = 2,
            songs = PluginCatalogPage(
                items = persistentListOf(
                    Song(id = "s-1", serverId = pluginServerId, title = "Track 1", displayArtist = artist.name),
                ),
                page = 1,
                isEnd = false,
            ),
            songsIsEnd = false,
            songsNextPage = 2,
        )

        val state1 = PluginArtistPaginationState.fromInitialDetail(initialDetail)
        assertTrue(state1.hasMoreAlbums)
        assertEquals(2, state1.nextAlbumsPageToLoad)
        assertTrue(state1.hasMoreSongs)
        assertEquals(2, state1.nextSongsPageToLoad)

        // Page 2 contains an overlapping album (alb-50) plus alb-51..100
        val (mergedAfterPage2, state2) = state1.mergeAlbumsPageResult(
            existingAlbums = initialDetail.albums.items,
            pageResult = PluginCatalogPage(items = makeAlbums(50..100), page = 2, isEnd = false),
        )
        assertEquals(100, mergedAfterPage2.size)
        assertEquals(100, mergedAfterPage2.map { it.id }.toSet().size)
        assertTrue(state2.hasMoreAlbums)
        assertEquals(3, state2.nextAlbumsPageToLoad)

        // Page 3 reaches catalog album #107 through #139 and marks isEnd = true
        val (mergedAfterPage3, state3) = state2.mergeAlbumsPageResult(
            existingAlbums = mergedAfterPage2,
            pageResult = PluginCatalogPage(items = makeAlbums(101..139), page = 3, isEnd = true),
        )
        assertEquals(139, mergedAfterPage3.size)
        assertTrue(mergedAfterPage3.any { it.id == "alb-107" && it.title == "Classic Studio Album" })
        assertFalse(state3.hasMoreAlbums)
        assertNull(state3.nextAlbumsPageToLoad)
        assertEquals(3, state3.albumsPage)
    }

    @Test
    fun artistPaginationStopsWhenNextPageHasNoNewUniqueItems() {
        val page1Albums = persistentListOf(
            Album(id = "alb-1", serverId = pluginServerId, title = "First", displayArtist = "Artist"),
            Album(id = "alb-2", serverId = pluginServerId, title = "Second", displayArtist = "Artist"),
        )
        val state1 = PluginArtistPaginationState(
            albumsPage = 1,
            albumsIsEnd = false,
            albumsNextPage = 2,
        )

        // Broken plugin returns duplicates with isEnd = false -> must halt to avoid infinite loop
        val (merged, state2) = state1.mergeAlbumsPageResult(
            existingAlbums = page1Albums,
            pageResult = PluginCatalogPage(items = page1Albums, page = 2, isEnd = false),
        )
        assertEquals(2, merged.size)
        assertTrue(state2.albumsIsEnd)
        assertFalse(state2.hasMoreAlbums)
        assertNull(state2.nextAlbumsPageToLoad)
    }

    @Test
    fun artistSongsPaginationMergesDeduplicatesAndEndsCleanly() {
        val song1 = Song(id = "s-1", serverId = pluginServerId, title = "One", displayArtist = "Artist")
        val song2 = Song(id = "s-2", serverId = pluginServerId, title = "Two", displayArtist = "Artist")
        val song3 = Song(id = "s-3", serverId = pluginServerId, title = "Three", displayArtist = "Artist")

        val state1 = PluginArtistPaginationState(
            songs = persistentListOf(song1, song2),
            songsPage = 1,
            songsIsEnd = false,
            songsNextPage = 2,
        )
        val state2 = state1.mergeSongsPageResult(
            PluginCatalogPage(items = persistentListOf(song2, song3), page = 2, isEnd = true),
        )
        assertEquals(listOf("s-1", "s-2", "s-3"), state2.songs.map { it.id })
        assertFalse(state2.hasMoreSongs)
        assertNull(state2.nextSongsPageToLoad)
    }

    // -------------------------------------------------------------------------
    // 2. P0-1 Network Policy Summary, Permission Diff & Update Confirmation Flow
    // -------------------------------------------------------------------------

    @Test
    fun formatNetworkPolicySummaryCoversAllowlistUnrestrictedAndPrivateNetwork() {
        assertEquals(
            "Public Network · Private Network Blocked",
            formatPluginNetworkPolicySummary(PluginNetworkPolicy.UNRESTRICTED),
        )
        assertEquals(
            "Public & Private Networks (relaxed)",
            formatPluginNetworkPolicySummary(
                PluginNetworkPolicy(allowedHosts = emptyList(), allowPrivateNetwork = true),
            ),
        )
        assertEquals(
            "Allowed Hosts: api.example.com, *.cdn.example.com · Private Network Blocked",
            formatPluginNetworkPolicySummary(
                PluginNetworkPolicy(
                    allowedHosts = listOf("api.example.com", "*.cdn.example.com"),
                    allowPrivateNetwork = false,
                ),
            ),
        )
        assertEquals(
            "Allowed Hosts: a.example.com, b.example.com, c.example.com, d.example.com and 5 total · Private Network Allowed",
            formatPluginNetworkPolicySummary(
                PluginNetworkPolicy(
                    allowedHosts = listOf(
                        "a.example.com",
                        "b.example.com",
                        "c.example.com",
                        "d.example.com",
                        "e.example.com",
                    ),
                    allowPrivateNetwork = true,
                ),
            ),
        )
    }

    @Test
    fun permissionDiffDetectsExpandedDomainsAndRelaxedPrivateNetwork() {
        val oldPolicy = PluginNetworkPolicy(
            allowedHosts = listOf("api.example.com"),
            allowPrivateNetwork = false,
        )
        val expanded = PluginNetworkPolicy(
            allowedHosts = listOf("api.example.com", "cdn.example.com"),
            allowPrivateNetwork = true,
        )
        val diff = PluginPermissionDiff.compute(
            existingDomains = emptyList(),
            existingPolicy = oldPolicy,
            incomingDomains = emptyList(),
            incomingPolicy = expanded,
        )
        assertTrue(diff.requiresConfirmation)
        assertEquals(listOf("cdn.example.com"), diff.addedDomains)
        assertTrue(diff.relaxedPrivateNetwork)

        val same = PluginPermissionDiff.compute(
            existingDomains = emptyList(),
            existingPolicy = oldPolicy,
            incomingDomains = emptyList(),
            incomingPolicy = oldPolicy,
        )
        assertFalse(same.requiresConfirmation)
        assertTrue(same.addedDomains.isEmpty())
        assertFalse(same.relaxedPrivateNetwork)
    }

    @Test
    fun pluginSourceViewModelRequiresConfirmationRoutesThroughConfirmPluginUpdate() = runTest(testDispatcher) {
        val preview = PluginPreviewInfo(
            pluginId = "demo-source",
            name = "Demo Source",
            version = "2.0.0",
            srcUrl = "https://plugins.example.com/demo.js",
            sourceCode = "module.exports = { platform: 'Demo Source' };",
            sha256Digest = "abc123",
            networkPolicy = PluginNetworkPolicy(
                allowedHosts = listOf("api.example.com", "new.example.com"),
                allowPrivateNetwork = true,
            ),
            minHostVersion = "2.0.32",
        )
        val diff = PluginPermissionDiff(
            addedDomains = listOf("new.example.com"),
            relaxedPrivateNetwork = true,
        )
        val fakeManager = FakePluginManager(
            onCheckUpdateFromUrl = { Result.success(PluginUpdateResult.RequiresConfirmation(preview, diff)) },
            onCheckUpdates = { force ->
                listOf(
                    PluginUpdateAvailability(
                        pluginId = "demo-source",
                        currentVersion = "1.0.0",
                        availableVersion = if (force) "2.0.0" else "2.0.0",
                        hasUpdate = true,
                    ),
                )
            },
        )
        val vm = createPluginSourceViewModel(fakeManager)

        var receivedResult: Result<PluginUpdateResult>? = null
        vm.checkPluginUpdateFromUrl("demo-source") { receivedResult = it }
        advanceUntilIdle()

        assertTrue(receivedResult?.getOrNull() is PluginUpdateResult.RequiresConfirmation)
        assertEquals(preview, vm.importState.value.pendingPreview)
        assertEquals(diff, vm.importState.value.pendingPermissionDiff)
        assertTrue(vm.importState.value.isPendingUpdate)
        assertEquals(PluginImportOrigin.STANDARD, vm.importState.value.origin)

        var confirmSuccess = false
        vm.confirmPendingImport { confirmSuccess = true }
        advanceUntilIdle()

        assertTrue(confirmSuccess)
        assertEquals(1, fakeManager.confirmUpdateCalls)
        assertEquals(0, fakeManager.confirmInstallCalls)
        assertNull(vm.importState.value.pendingPreview)
        assertNull(vm.importState.value.pendingPermissionDiff)
        assertFalse(vm.importState.value.isPendingUpdate)

        var checkedUpdates: List<PluginUpdateAvailability>? = null
        vm.checkPluginUpdates(force = true) { checkedUpdates = it }
        advanceUntilIdle()
        assertFalse(vm.isCheckingUpdates.value)
        assertEquals(1, checkedUpdates?.size)
        assertTrue(checkedUpdates?.first()?.hasUpdate == true)
    }

    // -------------------------------------------------------------------------
    // 3. P0-3 Typed userVariables & Structured Error Remediation
    // -------------------------------------------------------------------------

    @Test
    fun typedUserVariablesNormalizationSelectDisplayAndSafeHelpUrl() {
        val boolSpec = PluginUserVariableSpec(
            key = "skipPreview",
            name = "Skip Preview",
            type = PluginVariableType.BOOLEAN,
        )
        assertTrue(normalizeBooleanVariableValue("true"))
        assertTrue(normalizeBooleanVariableValue("1"))
        assertTrue(normalizeBooleanVariableValue("YES"))
        assertTrue(normalizeBooleanVariableValue("on"))
        assertFalse(normalizeBooleanVariableValue("false"))
        assertFalse(normalizeBooleanVariableValue(""))
        assertFalse(normalizeBooleanVariableValue(null))
        assertEquals("true", formatBooleanVariableValue(true))
        assertEquals("false", formatBooleanVariableValue(false))
        assertEquals("true", normalizeVariableValueForSave(boolSpec, "yes"))
        assertEquals("false", normalizeVariableValueForSave(boolSpec, "off"))

        val selectSpec = PluginUserVariableSpec(
            key = "sortOrder",
            name = "Sort Order",
            hint = "Long explanatory hint that must stay in the caption rather than crowding the row value",
            type = PluginVariableType.SELECT,
            options = persistentListOf(
                PluginVariableOption(value = "hot", label = "Popular"),
                PluginVariableOption(value = "time", label = "Newest"),
            ),
        )
        assertEquals("Popular", resolveSelectVariableDisplayValue(selectSpec, "hot"))
        assertEquals("Newest", resolveSelectVariableDisplayValue(selectSpec, " time "))
        assertEquals("custom", resolveSelectVariableDisplayValue(selectSpec, "custom"))
        assertNull(resolveSelectVariableDisplayValue(selectSpec, "  "))
        assertEquals("Please select", resolveSelectVariableRowValue(selectSpec, "", "Please select"))
        assertEquals("Popular", resolveSelectVariableRowValue(selectSpec, "hot", "Please select"))

        val legacySecret = PluginUserVariableSpec(
            key = "token",
            name = "Token",
            secret = true,
            helpUrl = "https://docs.example.com/setup/token",
        )
        assertEquals(PluginVariableType.PASSWORD, legacySecret.effectiveType)
        assertEquals("https://docs.example.com/setup/token", legacySecret.safeHelpUrl)
        assertEquals("docs.example.com", extractHelpLinkDisplayHost(legacySecret.safeHelpUrl!!))

        val unsafeHelp = PluginUserVariableSpec(
            key = "unsafe",
            name = "Unsafe",
            helpUrl = "http://insecure.example.com/help",
        )
        assertNull(unsafeHelp.safeHelpUrl)
        assertNull(
            PluginUserVariableSpec(key = "js", name = "JS", helpUrl = "javascript:alert(1)").safeHelpUrl,
        )
    }

    @Test
    fun errorRemediationAndMessagesClassifyStructuredPluginExceptions() {
        val authErr = PluginSourceException(PluginErrorCode.AUTH_REQUIRED, "Need sign in")
        val expiredErr = PluginSourceException(PluginErrorCode.AUTH_EXPIRED, "Token expired")
        val setupErr = PluginSourceException(PluginErrorCode.SETUP_REQUIRED, "Missing parameter")
        val wrappedSetup = RuntimeException("outer", setupErr)
        val rateLimitErr = PluginSourceException(PluginErrorCode.RATE_LIMITED, "")
        val networkErr = IOException("connection reset")

        assertEquals(PluginErrorRemediation.SIGN_IN, resolvePluginErrorRemediation(authErr))
        assertNull(resolvePluginErrorRemediation(authErr)?.toInitialAuthTab())
        assertEquals(PluginErrorRemediation.SIGN_IN, resolvePluginErrorRemediation(expiredErr))
        assertTrue(isPluginAuthFailure(authErr))
        assertFalse(isPluginSetupFailure(authErr))

        assertEquals(PluginErrorRemediation.CONFIGURE_VARS, resolvePluginErrorRemediation(setupErr))
        assertEquals(PluginAuthTab.VARIABLES, resolvePluginErrorRemediation(setupErr)?.toInitialAuthTab())
        assertEquals(PluginErrorRemediation.CONFIGURE_VARS, resolvePluginErrorRemediation(wrappedSetup))
        assertTrue(isPluginSetupFailure(wrappedSetup))
        assertFalse(isPluginAuthFailure(setupErr))

        assertNull(resolvePluginErrorRemediation(rateLimitErr))
        assertNull(resolvePluginErrorRemediation(networkErr))

        val strings = mapOf(
            R.string.plugin_error_auth_required to "Sign in required",
            R.string.plugin_error_auth_expired to "Session expired",
            R.string.plugin_error_setup_required to "Configure plugin parameters first",
            R.string.plugin_error_rate_limited to "Rate limited",
            R.string.detail_load_error_timeout to "Timed out",
            R.string.detail_load_error_network to "Network unreachable",
            R.string.detail_load_error_generic to "Load failed",
        )
        val lookup: (Int, Array<out Any>) -> String = { id, _ -> strings[id] ?: "res#$id" }

        assertEquals("Need sign in", ErrorMessages.formatDetailLoadError(authErr, lookup))
        assertEquals(
            "Sign in required",
            ErrorMessages.formatDetailLoadError(PluginSourceException(PluginErrorCode.AUTH_REQUIRED, ""), lookup),
        )
        assertEquals(
            "Session expired",
            ErrorMessages.formatDetailLoadError(PluginSourceException(PluginErrorCode.AUTH_EXPIRED, ""), lookup),
        )
        assertEquals(
            "Configure plugin parameters first",
            ErrorMessages.formatDetailLoadError(PluginSourceException(PluginErrorCode.SETUP_REQUIRED, ""), lookup),
        )
        assertEquals("Rate limited", ErrorMessages.formatDetailLoadError(rateLimitErr, lookup))
    }

    // -------------------------------------------------------------------------
    // 4. P1-3 minHostVersion Compatibility
    // -------------------------------------------------------------------------

    @Test
    fun minHostVersionComparatorValidatesAgainstCurrentHostVersion() {
        assertTrue(PluginHostVersionComparator.isHostCompatible(minHostVersion = null, currentHostVersion = "2.0.32"))
        assertTrue(PluginHostVersionComparator.isHostCompatible(minHostVersion = "2.0.32", currentHostVersion = "2.0.32"))
        assertTrue(PluginHostVersionComparator.isHostCompatible(minHostVersion = "2.0.31", currentHostVersion = "2.0.32"))
        assertFalse(PluginHostVersionComparator.isHostCompatible(minHostVersion = "2.0.33", currentHostVersion = "2.0.32"))
        assertFalse(PluginHostVersionComparator.isHostCompatible(minHostVersion = "3.0.0", currentHostVersion = "2.0.32"))
    }

    // -------------------------------------------------------------------------
    // 5. P2-1 Deep Link Validation & Non-Silent Preview Flow
    // -------------------------------------------------------------------------

    @Test
    fun deepLinkParserAcceptsOnlyHttpsInstallLinksAndRejectsUnsafeSchemes() {
        val validEncoded = "weilox://install-plugin?url=https%3A%2F%2Fplugins.example.com%2Faudio.js"
        assertTrue(PluginDeepLinkParser.isPluginInstallDeepLink(validEncoded))
        assertEquals(
            "https://plugins.example.com/audio.js",
            PluginDeepLinkParser.extractPluginScriptUrl(validEncoded),
        )

        val validPlain = "weilox://install-plugin?url=https://example.com/test.js&ref=share"
        assertTrue(PluginDeepLinkParser.isPluginInstallDeepLink(validPlain))
        assertEquals(
            "https://example.com/test.js",
            PluginDeepLinkParser.extractPluginScriptUrl(validPlain),
        )

        // Must reject non-HTTPS, missing url, or unrelated deep links
        assertNull(PluginDeepLinkParser.extractPluginScriptUrl("weilox://install-plugin?url=http://example.com/test.js"))
        assertNull(PluginDeepLinkParser.extractPluginScriptUrl("weilox://install-plugin?url=file:///sdcard/plugin.js"))
        assertNull(PluginDeepLinkParser.extractPluginScriptUrl("weilox://install-plugin?url=javascript:alert(1)"))
        assertNull(PluginDeepLinkParser.extractPluginScriptUrl("weilox://install-plugin"))
        assertFalse(PluginDeepLinkParser.isPluginInstallDeepLink("https://install-plugin?url=https://example.com/test.js"))
        assertFalse(PluginDeepLinkParser.isPluginInstallDeepLink("weilox://open-album?id=1"))
    }

    @Test
    fun deepLinkPreviewNeverInstallsSilentlyUntilExplicitConfirmation() = runTest(testDispatcher) {
        val preview = PluginPreviewInfo(
            pluginId = "deeplink-demo",
            name = "DeepLink Demo",
            version = "1.2.0",
            srcUrl = "https://example.com/test.js",
            sourceCode = "module.exports = { platform: 'DeepLink Demo' };",
            sha256Digest = "deadbeef",
        )
        val fakeManager = FakePluginManager(
            onPreviewUrl = { Result.success(preview) },
        )
        val vm = createPluginSourceViewModel(fakeManager)

        vm.previewScriptUrl(
            rawUrl = "https://example.com/test.js",
            origin = PluginImportOrigin.DEEP_LINK,
        )
        advanceUntilIdle()

        // Preview MUST NOT trigger install automatically
        assertEquals(0, fakeManager.confirmInstallCalls)
        assertEquals(preview, vm.importState.value.pendingPreview)
        assertEquals(PluginImportOrigin.DEEP_LINK, vm.importState.value.origin)
        assertFalse(vm.importState.value.isPendingUpdate)
    }

    // -------------------------------------------------------------------------
    // 6. P2-2 Search Suggestions & Playlist Rename / Reorder
    // -------------------------------------------------------------------------

    @Test
    fun searchSuggestionsFilterDeduplicatesAndGatesByCapabilityAndQuery() {
        val filtered = filterPluginSearchSuggestions(
            query = "ambient",
            suggestions = listOf("  Ambient  ", "Ambient Piano", "ambient piano", "Ambient Drift", "", "Lo-fi Ambient"),
            maxCount = 2,
        )
        assertEquals(listOf("Ambient Piano", "Ambient Drift"), filtered)

        val unsupportedState = PluginSearchUiState(
            query = "ambient",
            supportsSuggestions = false,
            suggestions = persistentListOf("Ambient Piano"),
            suggestionsQuery = "ambient",
        )
        assertTrue(unsupportedState.displayedSuggestions.isEmpty())

        val staleState = PluginSearchUiState(
            query = "ambient",
            supportsSuggestions = true,
            suggestions = persistentListOf("Jazz"),
            suggestionsQuery = "jazz",
        )
        assertTrue(staleState.displayedSuggestions.isEmpty())

        val alignedState = PluginSearchUiState(
            query = " ambient ",
            supportsSuggestions = true,
            suggestions = persistentListOf("Ambient Piano", "Ambient Drift"),
            suggestionsQuery = "ambient",
        )
        assertEquals(listOf("Ambient Piano", "Ambient Drift"), alignedState.displayedSuggestions)
    }

    @Test
    fun playlistRenameAndTrackReorderHelpersAndContextMenuGating() {
        val pl1 = Playlist(id = "pl-1", serverId = pluginServerId, name = "Old Title", songCount = 3)
        val pl2 = Playlist(id = "pl-2", serverId = pluginServerId, name = "Other List", songCount = 5)
        val libraryState = PluginLibraryState(
            serverId = pluginServerId,
            createdPlaylists = persistentListOf(pl1, pl2),
        )
        val renamed = libraryState.withCreatedPlaylistRenamed(playlistId = "pl-1", newTitle = "New Title")
        assertEquals("New Title", renamed.createdPlaylists[0].name)
        assertEquals("Other List", renamed.createdPlaylists[1].name)

        // Track reorder helper
        val tracks = listOf("t1", "t2", "t3")
        assertEquals(listOf("t2", "t1", "t3"), movePlaylistTrack(tracks, fromIndex = 1, toIndex = 0))
        assertEquals(listOf("t1", "t3", "t2"), movePlaylistTrack(tracks, fromIndex = 1, toIndex = 2))
        assertNull(movePlaylistTrack(tracks, fromIndex = 0, toIndex = -1))
        assertNull(movePlaylistTrack(tracks, fromIndex = 1, toIndex = 1))

        // Playlist Detail more menu gating for rename
        val withoutRename = buildPlaylistDetailMoreMenuActions(
            hasSongs = true,
            canCustomizeCover = false,
            hasCustomCover = false,
            customCoverLabel = "Cover",
            resetCoverLabel = "Reset",
            canRenamePlaylist = false,
        )
        assertFalse(withoutRename.any { it.id == PLAYLIST_MENU_ACTION_RENAME })

        val withRename = buildPlaylistDetailMoreMenuActions(
            hasSongs = true,
            canCustomizeCover = false,
            hasCustomCover = false,
            customCoverLabel = "Cover",
            resetCoverLabel = "Reset",
            canRenamePlaylist = true,
        )
        assertTrue(withRename.any { it.id == PLAYLIST_MENU_ACTION_RENAME })

        // Track leading actions respect boundaries
        val firstTrackActions = buildPlaylistTrackLeadingActions(
            songId = "t1",
            index = 0,
            totalCount = 3,
            canReorder = true,
            canRemove = true,
        ).map { it.id }
        assertEquals(listOf(PLAYLIST_TRACK_ACTION_MOVE_DOWN, PLAYLIST_TRACK_ACTION_REMOVE), firstTrackActions)

        val middleTrackActions = buildPlaylistTrackLeadingActions(
            songId = "t2",
            index = 1,
            totalCount = 3,
            canReorder = true,
            canRemove = false,
        ).map { it.id }
        assertEquals(listOf(PLAYLIST_TRACK_ACTION_MOVE_UP, PLAYLIST_TRACK_ACTION_MOVE_DOWN), middleTrackActions)

        val lastTrackActions = buildPlaylistTrackLeadingActions(
            songId = "t3",
            index = 2,
            totalCount = 3,
            canReorder = true,
            canRemove = true,
        ).map { it.id }
        assertEquals(listOf(PLAYLIST_TRACK_ACTION_MOVE_UP, PLAYLIST_TRACK_ACTION_REMOVE), lastTrackActions)

        // Playlist list context menu gating for rename
        val listMenuWithoutRename = buildPlaylistContextMenuActions(
            playlist = pl1,
            canRename = false,
            renameLabel = "重命名歌单",
        )
        assertFalse(listMenuWithoutRename.any { it.id == "rename_playlist" })
        val listMenuWithRename = buildPlaylistContextMenuActions(
            playlist = pl1,
            canRename = true,
            renameLabel = "重命名歌单",
        )
        assertTrue(listMenuWithRename.any { it.id == "rename_playlist" })
    }

    // -------------------------------------------------------------------------
    // Test Doubles (100% clean-room, zero Android framework calls)
    // -------------------------------------------------------------------------

    private fun createPluginSourceViewModel(fakeManager: PluginManager): PluginSourceViewModel {
        val serverRepo = Proxy.newProxyInstance(
            ServerRepository::class.java.classLoader,
            arrayOf(ServerRepository::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "observeServers" -> flowOf(emptyList<Any>())
                "observeActiveServer" -> flowOf(null)
                "getServers" -> emptyList<Any>()
                "upsertPluginServer", "deleteServer" -> Unit
                else -> null
            }
        } as ServerRepository

        val libraryRepo = Proxy.newProxyInstance(
            LibraryRepository::class.java.classLoader,
            arrayOf(LibraryRepository::class.java),
        ) { _, _, _ -> Unit } as LibraryRepository

        return PluginSourceViewModel(
            pluginManager = fakeManager,
            serverRepository = serverRepo,
            libraryRepository = libraryRepo,
            sessionCoordinator = ServerSessionCoordinator(
                disconnectAllConnections = {},
                stopLocalWatching = {},
                currentPlaybackServerId = { null },
                stopAndClearPlaybackQueue = {},
            ),
            readUriBytes = { Result.failure(UnsupportedOperationException("Not used")) },
            getString = { resId, _ -> "res#$resId" },
        )
    }

    private class FakePluginManager(
        private val onPreviewUrl: suspend (String) -> Result<PluginPreviewInfo> = {
            Result.failure(UnsupportedOperationException())
        },
        private val onCheckUpdateFromUrl: suspend (String) -> Result<PluginUpdateResult> = {
            Result.success(PluginUpdateResult.UpToDate)
        },
        private val onCheckUpdates: suspend (Boolean) -> List<PluginUpdateAvailability> = { emptyList() },
    ) : PluginManager {
        private val plugins = MutableStateFlow<ImmutableList<InstalledPlugin>>(persistentListOf())
        override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = plugins

        var confirmInstallCalls: Int = 0
        var confirmUpdateCalls: Int = 0

        private fun toInstalled(preview: PluginPreviewInfo) = InstalledPlugin(
            pluginId = preview.pluginId,
            serverId = ServerId.forPlugin(preview.pluginId),
            name = preview.name,
            version = preview.version,
            srcUrl = preview.srcUrl,
            networkPolicy = preview.networkPolicy,
            minHostVersion = preview.minHostVersion,
        )

        override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> =
            Result.failure(UnsupportedOperationException())

        override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> = onPreviewUrl(url)

        override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> {
            confirmInstallCalls++
            val installed = toInstalled(preview)
            plugins.value = persistentListOf(installed)
            return Result.success(PluginImportResult(plugin = installed))
        }

        override suspend fun confirmPluginUpdate(preview: PluginPreviewInfo): Result<PluginImportResult> {
            confirmUpdateCalls++
            val installed = toInstalled(preview)
            plugins.value = persistentListOf(installed)
            return Result.success(PluginImportResult(plugin = installed, replacedExisting = true))
        }

        override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> =
            Result.failure(UnsupportedOperationException())

        override suspend fun checkPluginUpdateFromUrl(pluginId: String): Result<PluginUpdateResult> =
            onCheckUpdateFromUrl(pluginId)

        override suspend fun checkPluginUpdates(force: Boolean): List<PluginUpdateAvailability> =
            onCheckUpdates(force)

        override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun uninstallPlugin(pluginId: String): Result<Unit> = Result.success(Unit)
        override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?): Result<Unit> = Result.success(Unit)
        override suspend fun getUserVariables(pluginId: String): Map<String, String> = emptyMap()
        override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> =
            Result.success(PluginAuthState())
        override suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> =
            Result.failure(UnsupportedOperationException())
        override suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> =
            Result.failure(UnsupportedOperationException())
        override suspend fun submitWebAuthCookies(
            pluginId: String,
            cookiesByDomain: Map<String, Map<String, String>>,
            rawCookieHeader: String?,
        ): Result<PluginAuthState> = Result.success(PluginAuthState())
        override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> =
            Result.success(PluginAuthState())
        override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> =
            Result.success(PluginAuthState())
        override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> = emptyList()
        override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> = Result.success(0)
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }
}
