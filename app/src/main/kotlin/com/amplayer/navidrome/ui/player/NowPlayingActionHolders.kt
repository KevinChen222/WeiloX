package com.amplayer.navidrome.ui.player

import android.content.Intent
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.sync.RemotePlayQueuePrompt
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.data.NowPlayingBadgeMode
import kotlinx.collections.immutable.ImmutableList

/**
 * Grouped transport control callbacks for [NowPlayingFullScreen].
 */
@Stable
data class NowPlayingTransportActions(
    val onTogglePlayPause: () -> Unit,
    val onSkipPrevious: () -> Unit,
    val onSkipNext: () -> Unit,
    val onSeekTo: (Long) -> Unit,
    val onSeekBy: (Long) -> Unit = {},
    val onToggleShuffle: () -> Unit,
    val onCycleRepeatMode: () -> Unit,
    val onToggleAutoplay: () -> Unit,
    val onToggleFavoriteCurrent: () -> Unit,
    val canRateSong: (Song) -> Boolean = { false },
    val onRateSong: (Song, Int) -> Unit = { _, _ -> },
    val onDismissError: () -> Unit,
    val onRetryPlayback: () -> Unit = {},
    val onRemediatePluginError: ((ServerId, PluginErrorCode) -> Unit)? = null,
)

/**
 * Grouped queue and track-row callbacks for [NowPlayingFullScreen].
 */
@Stable
data class NowPlayingQueueActions(
    val onToggleFavoriteSong: (Song) -> Unit,
    val onPlayNextSong: (Song) -> Unit,
    val onPlayLaterSong: (Song) -> Unit,
    val onSkipToQueueIndex: (Int) -> Unit,
    val onRemoveQueueItem: (String) -> Unit,
    val onMoveQueueItem: (Int, Int) -> Unit,
    val onPlayHistorySong: ((Song) -> Unit)? = null,
    val onSyncRemotePlayQueueNow: (() -> Unit)? = null,
    val onAdoptRemotePlayQueue: ((RemotePlayQueuePrompt) -> Unit)? = null,
    val onDismissRemotePlayQueuePrompt: (() -> Unit)? = null,
)

/**
 * Grouped lyrics control and visibility callbacks for [NowPlayingFullScreen].
 */
@Stable
data class NowPlayingLyricsActions(
    val onToggleTranslation: () -> Unit,
    val onToggleRomanization: () -> Unit,
    val onToggleInactiveLineBlur: () -> Unit = {},
    val onToggleKeepScreenOn: () -> Unit = {},
    val onAdjustOffsetMs: (Long) -> Unit,
    val onResetOffsetMs: () -> Unit,
    val onRetryFetch: () -> Unit,
    val onPanelVisibleChanged: ((Boolean) -> Unit)? = null,
)

/**
 * Grouped audio DSP, crossfade, equalizer, speed, and sleep timer callbacks for [NowPlayingFullScreen].
 */
@Stable
data class NowPlayingAudioActions(
    val onUpdateCrossfadeDurationSec: (Int) -> Unit,
    val onUpdateCrossfadeMode: (CrossfadeMode, Int?) -> Unit = { mode, sec ->
        when (mode) {
            CrossfadeMode.OFF -> onUpdateCrossfadeDurationSec(0)
            CrossfadeMode.FIXED -> onUpdateCrossfadeDurationSec((sec ?: 3).coerceAtLeast(1))
            CrossfadeMode.AUTOMIX -> Unit
        }
    },
    val onStartSleepTimer: (Int) -> Unit = {},
    val onStartSleepTimerEndOfTrack: () -> Unit = {},
    val onCancelSleepTimer: () -> Unit = {},
    val onSetPlaybackSpeed: (Float) -> Unit = {},
    val onSetPodcastOnlyPlaybackSpeedEnabled: (Boolean) -> Unit = {},
    val onSetLockPitch: (Boolean) -> Unit = {},
    val onSetEqEnabled: (Boolean) -> Unit = {},
    val onSelectEqPreset: (EqPreset) -> Unit = {},
    val onSetEqBandLevel: (Int, Int) -> Unit = { _, _ -> },
    val onCreateSystemEqIntent: () -> Intent = { Intent() },
    val onUpdateDspSettings: (DspSettings) -> Unit = {},
    val onSetPerDeviceProfilesEnabled: (Boolean) -> Unit = {},
    val onUpdatePerDeviceProfile: (PerDeviceAudioProfile) -> Unit = {},
    val onSetNowPlayingBadgeMode: (NowPlayingBadgeMode) -> Unit = {},
    val onUpdateStreamingQualityCeiling: (AudioQualityTier) -> Unit = {},
    val onUpdateWifiProfile: (TranscodeProfile) -> Unit = {},
    val onUpdateCellularProfile: (TranscodeProfile) -> Unit = {},
    val onUpdateDsdOutputMode: (DsdOutputMode) -> Unit = {},
    val onRetryUsbDeviceConnection: () -> Unit = {},
    val onReleaseUsbDevice: (Boolean) -> Unit = {},
)

/**
 * Grouped Go-To navigation, media info, and download callbacks for [NowPlayingFullScreen].
 */
@Stable
data class NowPlayingNavigationActions(
    val onGoToAlbum: (ServerId, String) -> Unit,
    val onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    val onGoToPodcast: ((ServerId, String, Podcast?) -> Unit)? = null,
    val onPrepareGoToAlbum: ((ServerId, String, Album?) -> Unit)? = null,
    val onPrepareGoToArtists: ((ServerId, ImmutableList<ArtistRef>) -> Unit)? = null,
    val onPrepareGoToPodcast: ((ServerId, String, Podcast?) -> Unit)? = null,
    val onShowMediaInfo: (Song) -> Unit,
    val onDownloadSong: ((Song) -> Unit)? = null,
)

/**
 * Grouped MiniPlayer ↔ Now Playing shared-element morph anchor callbacks for [NowPlayingFullScreen].
 */
@Stable
data class NowPlayingMorphCallbacks(
    val onHeroArtworkBoundsChanged: ((Rect) -> Unit)? = null,
    val onCompactArtworkBoundsChanged: ((Rect?) -> Unit)? = null,
    val onSubViewActiveChanged: ((Boolean) -> Unit)? = null,
    val onCompactArtworkAnchorActiveChanged: ((Boolean) -> Unit)? = null,
)
