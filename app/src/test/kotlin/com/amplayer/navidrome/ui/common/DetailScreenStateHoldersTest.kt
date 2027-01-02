package com.amplayer.navidrome.ui.common

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.hygiene.KotlinHygieneScanner
import com.amplayer.navidrome.ui.PodcastDetailActions
import com.amplayer.navidrome.ui.PodcastEpisodeDisplayState
import com.amplayer.navidrome.ui.PodcastSubscribeState
import com.amplayer.navidrome.ui.album.AlbumDetailCollectionActions
import com.amplayer.navidrome.ui.album.AlbumDownloadState
import com.amplayer.navidrome.ui.album.AlbumHeroPresentationState
import com.amplayer.navidrome.ui.navigation.DetailZoomTransitionState
import com.amplayer.navidrome.ui.plugin.DetailLoadStatusState
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.resolveAlbumSingleSongPlayCallback
import java.io.File
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailScreenStateHoldersTest {

    @Test
    fun `shared and screen-local detail state holders expose safe defaults and structural equality`() {
        val pagination = DetailPaginationState()
        assertFalse(pagination.hasMore)
        assertFalse(pagination.isLoadingMore)
        assertNull(pagination.loadMoreError)
        assertNull(pagination.onLoadMore)
        assertEquals(DetailPaginationState(), pagination)

        val playback = DetailPlaybackState()
        assertNull(playback.currentPlayingSongId)
        assertFalse(playback.isPlaying)
        assertEquals(DetailPlaybackState(currentPlayingSongId = "s-1", isPlaying = true), playback.copy(currentPlayingSongId = "s-1", isPlaying = true))

        val loadStatus = DetailLoadStatusState()
        assertFalse(loadStatus.isLoading)
        assertNull(loadStatus.errorMessage)
        assertNull(loadStatus.errorRemediation)
        assertNull(loadStatus.onRetry)
        assertNull(loadStatus.onOpenPluginAuth)
        assertEquals(
            PluginErrorRemediation.SIGN_IN,
            loadStatus.copy(errorRemediation = PluginErrorRemediation.SIGN_IN).errorRemediation,
        )

        val albumDownload = AlbumDownloadState()
        assertFalse(albumDownload.offlineMode)
        assertEquals(persistentSetOf<String>(), albumDownload.downloadedSongIds)
        assertNull(albumDownload.onDownloadAlbum)
        assertNull(albumDownload.onDownloadSong)

        val heroPresentation = AlbumHeroPresentationState(
            albumDescription = "Remastered edition",
            albumQualityBadge = AudioQualityBadge.Lossless,
        )
        assertEquals("Remastered edition", heroPresentation.albumDescription)
        assertEquals(AudioQualityBadge.Lossless, heroPresentation.albumQualityBadge)

        val subscribe = PodcastSubscribeState()
        assertFalse(subscribe.showSubscribeAction)
        assertFalse(subscribe.isSubscribed)
        assertNull(subscribe.onToggleSubscribe)

        val resume = EpisodeResumeProgress(
            episodeId = "ep-1",
            podcastId = "pc-1",
            positionMs = 15_000L,
            durationMs = 120_000L,
            updatedAtMs = 1_000L,
            completed = false,
        )
        val episodeDisplay = PodcastEpisodeDisplayState(
            sortOrder = PodcastEpisodeSortOrder.OLDEST_FIRST,
            episodeResumeMap = persistentMapOf("ep-1" to resume),
        )
        assertEquals(PodcastEpisodeSortOrder.OLDEST_FIRST, episodeDisplay.sortOrder)
        assertEquals(resume, episodeDisplay.episodeResumeMap["ep-1"])

        var playedIndex = -1
        val albumActions = AlbumDetailCollectionActions(
            onPlayAlbum = { _: Album, _: List<Song>, idx: Int, _: Boolean -> playedIndex = idx },
        )
        assertNull(albumActions.onToggleFavoriteAlbum)
        assertEquals(-1, playedIndex)

        var podcastPlayed = false
        val podcastActions = PodcastDetailActions(
            onPlayEpisodes = { _, _, _ -> podcastPlayed = true },
        )
        assertNull(podcastActions.onPlayLatestEpisode)
        assertNull(podcastActions.onGoToArtists)
        assertFalse(podcastPlayed)
    }

    @Test
    fun `resolveAlbumSingleSongPlayCallback returns null for NoOpSongActions and delegates for real SongActions`() {
        assertNull(resolveAlbumSingleSongPlayCallback(NoOpSongActions))

        var playedSongId: String? = null
        val realActions = object : SongActions {
            override fun playSingleSongOnly(song: Song) {
                playedSongId = song.id
            }
        }
        val callback = resolveAlbumSingleSongPlayCallback(realActions)
        assertNotNull(callback)
        callback!!.invoke(
            Song(
                id = "sg-42",
                serverId = ServerId("srv-1"),
                title = "Track 42",
                displayArtist = "Artist",
            ),
        )
        assertEquals("sg-42", playedSongId)
    }

    @Test
    fun `DetailZoomTransitionState keeps per-frame providers deferred without recreating state`() {
        var hideArtwork = false
        var hideShadow = false
        var topChromeAlpha = 1f
        var shadowStrength = 1f

        val zoomState = DetailZoomTransitionState(
            isZoomTransitioning = true,
            hideHeroArtworkProvider = { hideArtwork },
            hideHeroShadowProvider = { hideShadow },
            topChromeAlphaProvider = { topChromeAlpha },
            heroShadowStrengthProvider = { shadowStrength },
        )

        assertEquals(false, zoomState.hideHeroArtworkProvider?.invoke())
        assertEquals(false, zoomState.hideHeroShadowProvider?.invoke())
        assertEquals(1f, zoomState.topChromeAlphaProvider?.invoke())
        assertEquals(1f, zoomState.heroShadowStrengthProvider?.invoke())

        // Mutate per-frame animation signals and read through the exact same immutable holder
        hideArtwork = true
        hideShadow = true
        topChromeAlpha = 0.25f
        shadowStrength = 0.4f

        assertEquals(true, zoomState.hideHeroArtworkProvider?.invoke())
        assertEquals(true, zoomState.hideHeroShadowProvider?.invoke())
        assertEquals(0.25f, zoomState.topChromeAlphaProvider?.invoke())
        assertEquals(0.4f, zoomState.heroShadowStrengthProvider?.invoke())
    }

    @Test
    fun `all detail state holders are annotated Immutable and ui common never imports ui plugin`() {
        val holders = listOf(
            DetailPaginationState::class.java,
            DetailPlaybackState::class.java,
            DetailLoadStatusState::class.java,
            DetailZoomTransitionState::class.java,
            AlbumDownloadState::class.java,
            AlbumDetailCollectionActions::class.java,
            AlbumHeroPresentationState::class.java,
            PodcastSubscribeState::class.java,
            PodcastEpisodeDisplayState::class.java,
            PodcastDetailActions::class.java,
        )
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val holderFiles = listOf(
            "app/src/main/kotlin/com/amplayer/navidrome/ui/common/DetailScreenStateHolders.kt",
            "app/src/main/kotlin/com/amplayer/navidrome/ui/plugin/DetailLoadStatusState.kt",
            "app/src/main/kotlin/com/amplayer/navidrome/ui/navigation/DetailZoomTransitionState.kt",
            "app/src/main/kotlin/com/amplayer/navidrome/ui/album/AlbumDetailStateHolders.kt",
            "app/src/main/kotlin/com/amplayer/navidrome/ui/PodcastDetailStateHolders.kt",
        )
        val combinedSource = holderFiles.joinToString("\n") { rel ->
            File(repoRoot, rel).readText()
        }
        for (clazz in holders) {
            assertTrue(
                "${clazz.simpleName} must be declared with @Immutable",
                Regex("@Immutable\\s+data\\s+class\\s+${clazz.simpleName}\\b").containsMatchIn(combinedSource),
            )
        }
        // Keep Immutable import referenced in bytecode
        assertEquals("Immutable", Immutable::class.java.simpleName)

        // Ensure ui.common never introduces a reverse dependency onto ui.plugin
        val commonHolderSource = File(repoRoot, holderFiles.first()).readText()
        assertFalse(
            "DetailScreenStateHolders.kt in ui.common must not import ui.plugin",
            commonHolderSource.contains("com.amplayer.navidrome.ui.plugin"),
        )
    }
}
