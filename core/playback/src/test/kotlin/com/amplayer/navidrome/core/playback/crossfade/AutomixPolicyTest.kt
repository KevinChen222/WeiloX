package com.amplayer.navidrome.core.playback.crossfade

import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomixPolicyTest {

    private val srv = ServerId("srv-1")

    private fun track(
        id: String,
        albumId: String = "alb-$id",
        trackNumber: Int? = 1,
        discNumber: Int = 1,
        serverId: ServerId = srv,
        path: String? = null,
    ): Song = Song(
        id = id,
        serverId = serverId,
        title = "Track $id",
        albumId = albumId,
        displayArtist = "Artist",
        trackNumber = trackNumber,
        discNumber = discNumber,
        durationMs = 200_000L,
        path = path,
    )

    private fun baseAutomixInput(
        current: Song = track("t1", albumId = "alb-1", trackNumber = 1),
        next: Song = track("t2", albumId = "alb-2", trackNumber = 1),
    ) = AutomixPolicyInput(
        mode = CrossfadeMode.AUTOMIX,
        fixedCrossfadeDurationSec = 5,
        currentSong = current,
        nextSong = next,
        isShuffleEnabled = false,
    )

    @Test
    fun eligibleDifferentAlbumTracks_enableAutomixOrFixedPerMode() {
        assertEquals(AutomixTransitionDecision.AutomixEligible, AutomixPolicy.evaluate(baseAutomixInput()))
        assertEquals(
            AutomixTransitionDecision.FixedCrossfade(5, AutomixDecisionReason.ACTIVE_FIXED),
            AutomixPolicy.evaluate(baseAutomixInput().copy(mode = CrossfadeMode.FIXED)),
        )
        assertEquals(
            AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.MODE_OFF),
            AutomixPolicy.evaluate(baseAutomixInput().copy(mode = CrossfadeMode.OFF)),
        )
    }

    @Test
    fun sequentialAlbumAndSameCueSource_strictlyStayGaplessInAutomix() {
        val alb1 = track("t1", albumId = "alb-same", trackNumber = 1)
        val alb2 = track("t2", albumId = "alb-same", trackNumber = 2)
        val albumDecision = AutomixPolicy.evaluate(baseAutomixInput(alb1, alb2))
        assertEquals(
            AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.SEQUENTIAL_ALBUM_GAPLESS),
            albumDecision,
        )
        // Shuffle enabled lifts sequential album exemption
        assertEquals(
            AutomixTransitionDecision.AutomixEligible,
            AutomixPolicy.evaluate(baseAutomixInput(alb1, alb2).copy(isShuffleEnabled = true)),
        )

        val local = ServerId("local:music")
        val uri = "content://documents/album.flac"
        val cue1 = track("c1", serverId = local, path = LocalCuePlaybackPath(uri, 0, 200_000).encode())
        val cue2 = track("c2", serverId = local, path = LocalCuePlaybackPath(uri, 200_000, null).encode())
        assertEquals(
            AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.SAME_CUE_SOURCE_GAPLESS),
            AutomixPolicy.evaluate(baseAutomixInput(cue1, cue2).copy(isShuffleEnabled = true)),
        )
    }

    @Test
    fun podcastsAndRepeatOne_areStrictlyDisabled() {
        val ep = track("ep_42", albumId = "pod-1")
        val music = track("t2", albumId = "alb-2")
        assertEquals(
            AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.PODCAST_EXEMPT),
            AutomixPolicy.evaluate(baseAutomixInput(ep, music)),
        )
        assertEquals(
            AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.PODCAST_EXEMPT),
            AutomixPolicy.evaluate(baseAutomixInput(music, ep)),
        )
        assertEquals(
            AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.PODCAST_EXEMPT),
            AutomixPolicy.evaluate(baseAutomixInput().copy(sourceType = QueueSourceType.PODCAST)),
        )
        assertEquals(
            AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.REPEAT_ONE),
            AutomixPolicy.evaluate(baseAutomixInput().copy(repeatMode = RepeatMode.ONE)),
        )
    }

    @Test
    fun directBypassBitPerfectExternalEqAndSleepTimer_strictlyBypass() {
        assertEquals(
            AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.DIRECT_BYPASS),
            AutomixPolicy.evaluate(baseAutomixInput().copy(directBypass = true)),
        )
        assertEquals(
            AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.ANDROID14_BIT_PERFECT),
            AutomixPolicy.evaluate(
                baseAutomixInput().copy(outputBackendPreference = AudioOutputBackendPreference.ANDROID14_BIT_PERFECT),
            ),
        )
        assertEquals(
            AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.ANDROID14_BIT_PERFECT),
            AutomixPolicy.evaluate(
                baseAutomixInput().copy(activeMixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE),
            ),
        )
        assertEquals(
            AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.EXTERNAL_SESSION_EQUALIZER),
            AutomixPolicy.evaluate(baseAutomixInput().copy(hasSessionEqualizer = true)),
        )
        assertEquals(
            AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.SLEEP_TIMER_BLOCKED),
            AutomixPolicy.evaluate(baseAutomixInput().copy(sleepTimerBlocksCrossfade = true)),
        )
    }

    @Test
    fun sabrPreviewDrmAndUnbufferedWeakNetwork_skipPcmAndFallBackGracefully() {
        // SABR v1 -> 0s gapless
        assertEquals(
            AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.SABR_STREAM_UNSUPPORTED),
            AutomixPolicy.evaluate(baseAutomixInput().copy(isCurrentOrNextSabr = true)),
        )
        // Preview clip -> 0s gapless
        assertEquals(
            AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.PREVIEW_CLIP_UNSUPPORTED),
            AutomixPolicy.evaluate(baseAutomixInput().copy(isCurrentOrNextPreview = true)),
        )
        // MediaDrm -> skips PCM analysis, falls back to fixed crossfade if configured else 0s gapless
        assertEquals(
            AutomixTransitionDecision.FixedCrossfade(5, AutomixDecisionReason.DRM_PROTECTED_SKIP_PCM),
            AutomixPolicy.evaluate(baseAutomixInput().copy(isCurrentOrNextDrm = true, fixedCrossfadeDurationSec = 5)),
        )
        assertEquals(
            AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.DRM_PROTECTED_SKIP_PCM),
            AutomixPolicy.evaluate(baseAutomixInput().copy(isCurrentOrNextDrm = true, fixedCrossfadeDurationSec = 0)),
        )
        // Unbuffered next track on weak/metered network -> 0s gapless (never stalls secondary)
        assertEquals(
            AutomixTransitionDecision.NativeGapless(AutomixDecisionReason.UNBUFFERED_OR_WEAK_NETWORK_SKIP_PCM),
            AutomixPolicy.evaluate(
                baseAutomixInput().copy(
                    isNextTrackBufferedForAnalysis = false,
                    isWeakOrMeteredNetwork = true,
                    fixedCrossfadeDurationSec = 5,
                ),
            ),
        )
        // Unbuffered next track on normal network with fallback sec > 0 -> graceful fixed crossfade
        val unbufferedFallback = AutomixPolicy.evaluate(
            baseAutomixInput().copy(
                isNextTrackBufferedForAnalysis = false,
                isWeakOrMeteredNetwork = false,
                fixedCrossfadeDurationSec = 4,
            ),
        )
        assertTrue(unbufferedFallback is AutomixTransitionDecision.FixedCrossfade)
        assertEquals(4, (unbufferedFallback as AutomixTransitionDecision.FixedCrossfade).durationSec)
    }
}
