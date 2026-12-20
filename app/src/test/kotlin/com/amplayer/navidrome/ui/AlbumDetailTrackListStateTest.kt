package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.server.ServerEndpointDraft
import com.amplayer.navidrome.ui.server.ServerEndpointDraftLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumDetailTrackListStateTest {

    @Test
    fun emptyAndLoadingResolvesToLoadingState() {
        assertEquals(
            AlbumDetailTrackListState.LOADING,
            resolveAlbumDetailTrackListState(
                hasSongs = false,
                isLoading = true,
                errorMessage = null,
                offlineMode = false,
            ),
        )
        assertEquals(
            AlbumDetailTrackListState.LOADING,
            resolveAlbumDetailTrackListState(
                hasSongs = false,
                isLoading = true,
                errorMessage = "stale error",
                offlineMode = true,
            ),
        )
    }

    @Test
    fun emptyWithNonBlankErrorResolvesToEmptyErrorState() {
        assertEquals(
            AlbumDetailTrackListState.EMPTY_ERROR,
            resolveAlbumDetailTrackListState(
                hasSongs = false,
                isLoading = false,
                errorMessage = "服务器请求过于频繁",
                offlineMode = false,
            ),
        )
        assertEquals(
            AlbumDetailTrackListState.EMPTY_ERROR,
            resolveAlbumDetailTrackListState(
                hasSongs = false,
                isLoading = false,
                errorMessage = "连接超时",
                offlineMode = true,
            ),
        )
    }

    @Test
    fun emptyWithoutErrorRespectsOfflineModeAndTreatsBlankErrorAsAbsent() {
        assertEquals(
            AlbumDetailTrackListState.EMPTY_OFFLINE,
            resolveAlbumDetailTrackListState(
                hasSongs = false,
                isLoading = false,
                errorMessage = null,
                offlineMode = true,
            ),
        )
        assertEquals(
            AlbumDetailTrackListState.EMPTY_OFFLINE,
            resolveAlbumDetailTrackListState(
                hasSongs = false,
                isLoading = false,
                errorMessage = "   ",
                offlineMode = true,
            ),
        )
        assertEquals(
            AlbumDetailTrackListState.EMPTY_NO_TRACKS,
            resolveAlbumDetailTrackListState(
                hasSongs = false,
                isLoading = false,
                errorMessage = null,
                offlineMode = false,
            ),
        )
        assertEquals(
            AlbumDetailTrackListState.EMPTY_NO_TRACKS,
            resolveAlbumDetailTrackListState(
                hasSongs = false,
                isLoading = false,
                errorMessage = "",
                offlineMode = false,
            ),
        )
    }

    @Test
    fun cachedSongsAlwaysResolveToContentEvenWhenLoadingOrRefreshFailed() {
        assertEquals(
            AlbumDetailTrackListState.CONTENT,
            resolveAlbumDetailTrackListState(
                hasSongs = true,
                isLoading = false,
                errorMessage = null,
                offlineMode = false,
            ),
        )
        assertEquals(
            AlbumDetailTrackListState.CONTENT,
            resolveAlbumDetailTrackListState(
                hasSongs = true,
                isLoading = true,
                errorMessage = null,
                offlineMode = false,
            ),
        )
        assertEquals(
            AlbumDetailTrackListState.CONTENT,
            resolveAlbumDetailTrackListState(
                hasSongs = true,
                isLoading = false,
                errorMessage = "刷新失败：503",
                offlineMode = false,
            ),
        )
    }

    @Test
    fun buildServerDraftPropagatesBackgroundCatalogSyncPreference() {
        val endpoint = listOf(ServerEndpointDraft(id = "ep-1", url = "https://music.example.com"))

        val defaultNew = ServerEndpointDraftLogic.buildServerDraft(
            existingServer = null,
            name = "Home",
            endpoints = endpoint,
            routeMode = EndpointRouteMode.AUTO,
            preferredEndpointId = null,
            username = "alice",
            secret = "secret",
            authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        )
        assertTrue(defaultNew.backgroundCatalogSyncEnabled)

        val disabledNew = ServerEndpointDraftLogic.buildServerDraft(
            existingServer = null,
            name = "Shared",
            endpoints = endpoint,
            routeMode = EndpointRouteMode.AUTO,
            preferredEndpointId = null,
            username = "alice",
            secret = "secret",
            authMode = AuthMode.SUBSONIC_TOKEN_SALT,
            backgroundCatalogSyncEnabled = false,
        )
        assertFalse(disabledNew.backgroundCatalogSyncEnabled)

        val existingDisabled = ServerConfig(
            id = ServerId("srv-1"),
            name = "Shared",
            primaryUrl = "https://music.example.com",
            username = "alice",
            authMode = AuthMode.SUBSONIC_TOKEN_SALT,
            backgroundCatalogSyncEnabled = false,
        )
        val preservedFromExisting = ServerEndpointDraftLogic.buildServerDraft(
            existingServer = existingDisabled,
            name = "Shared",
            endpoints = endpoint,
            routeMode = EndpointRouteMode.AUTO,
            preferredEndpointId = null,
            username = "alice",
            secret = "",
            authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        )
        assertFalse(preservedFromExisting.backgroundCatalogSyncEnabled)
    }

    @Test
    fun albumTopScrimAlphaStaysZeroAtRestAndRampsSmoothlyOnScroll() {
        assertEquals(0f, computeAlbumTopScrimAlpha(0, 0, rampPx = 54f), 1e-5f)
        assertEquals(0f, computeAlbumTopScrimAlpha(0, -10, rampPx = 54f), 1e-5f)
        assertEquals(0.5f, computeAlbumTopScrimAlpha(0, 27, rampPx = 54f), 1e-5f)
        assertEquals(1f, computeAlbumTopScrimAlpha(0, 54, rampPx = 54f), 1e-5f)
        assertEquals(1f, computeAlbumTopScrimAlpha(0, 120, rampPx = 54f), 1e-5f)
        assertEquals(1f, computeAlbumTopScrimAlpha(1, 0, rampPx = 54f), 1e-5f)
    }
}
