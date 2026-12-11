package com.amplayer.navidrome.ui.player

import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupManager
import com.amplayer.navidrome.backup.V2ExportAssessment
import com.amplayer.navidrome.backup.restoredPlaybackSettings
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.ui.settings.cellularPresets
import com.amplayer.navidrome.ui.settings.streamingQualityCeilingLabel
import com.amplayer.navidrome.ui.settings.wifiPresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalPathQualityCeilingAndBackupTest {

    private fun songFor(serverId: ServerId, payloadJson: String? = null): Song = Song(
        id = "song_1",
        serverId = serverId,
        title = "Sample Track",
        displayArtist = "Sample Artist",
        sourcePayloadJson = payloadJson,
    )

    @Test
    fun `resolveSignalPathQualitySelectorMode adapts cleanly by source and network`() {
        val pluginSong = songFor(ServerId("plugin:demo_stream"))
        val subsonicSong = songFor(ServerId("subsonic_1"))
        val localSong = songFor(ServerId("local:main"))

        assertEquals(
            SignalPathQualitySelectorMode.PLUGIN_CEILING,
            resolveSignalPathQualitySelectorMode(pluginSong, isMeteredNetwork = false),
        )
        assertEquals(
            SignalPathQualitySelectorMode.PLUGIN_CEILING,
            resolveSignalPathQualitySelectorMode(pluginSong, isMeteredNetwork = true),
        )
        assertEquals(
            SignalPathQualitySelectorMode.SUBSONIC_WIFI,
            resolveSignalPathQualitySelectorMode(subsonicSong, isMeteredNetwork = false),
        )
        assertEquals(
            SignalPathQualitySelectorMode.SUBSONIC_CELLULAR,
            resolveSignalPathQualitySelectorMode(subsonicSong, isMeteredNetwork = true),
        )
        assertEquals(
            SignalPathQualitySelectorMode.HIDDEN,
            resolveSignalPathQualitySelectorMode(localSong, isMeteredNetwork = false),
        )
        assertEquals(
            SignalPathQualitySelectorMode.HIDDEN,
            resolveSignalPathQualitySelectorMode(null, isMeteredNetwork = false),
        )
    }

    @Test
    fun `parseSongAvailableQualityTiers supports object map and array formats`() {
        val fromObject = parseSongAvailableQualityTiers(
            """{"qualities":{"hires":{"size":50000},"super":{"size":30000},"standard":{},"unknown":{}}}""",
        )
        assertEquals(
            setOf(AudioQualityTier.HI_RES, AudioQualityTier.LOSSLESS, AudioQualityTier.STANDARD),
            fromObject,
        )

        val fromArray = parseSongAvailableQualityTiers(
            """{"qualities":["high","low","invalid"]}""",
        )
        assertEquals(
            setOf(AudioQualityTier.HIGH, AudioQualityTier.LOW),
            fromArray,
        )

        assertTrue(parseSongAvailableQualityTiers("not-json").isEmpty())
        assertTrue(parseSongAvailableQualityTiers(null).isEmpty())
    }

    @Test
    fun `buildSignalPathCeilingMenuActions lists all 5 tiers in order and resolves selections`() {
        val actions = buildSignalPathCeilingMenuActions(current = AudioQualityTier.HI_RES)

        assertEquals(AudioQualityTier.CEILING_ORDER.size, actions.size)
        assertEquals(streamingQualityCeilingLabel(AudioQualityTier.HI_RES), actions.first().label)
        assertTrue(actions.first().isActive)
        assertEquals(1, actions.count { it.isActive })

        actions.forEachIndexed { index, action ->
            assertEquals(AudioQualityTier.CEILING_ORDER[index], resolveSignalPathCeilingAction(action.id))
        }
        assertNull(resolveSignalPathCeilingAction("unrelated_action"))
    }

    @Test
    fun `buildSignalPathTranscodeMenuActions builds wifi and cellular presets and resolves selection`() {
        val wifiActions = buildSignalPathTranscodeMenuActions(
            presets = wifiPresets,
            current = TranscodeProfile.WiFiDefault,
        )
        assertTrue(wifiActions.any { it.isActive })
        val firstResolved = resolveSignalPathTranscodeAction(
            presets = wifiPresets,
            current = TranscodeProfile.WiFiDefault,
            actionId = wifiActions.first().id,
        )
        assertEquals(TranscodeProfile.WiFiDefault, firstResolved)

        val opus160 = TranscodeProfile(format = AudioFormat.OPUS, maxBitRateKbps = 160)
        val cellActions = buildSignalPathTranscodeMenuActions(
            presets = cellularPresets,
            current = opus160,
        )
        assertTrue(cellActions.any { it.isActive && it.id.endsWith(opus160.cacheKeySegment) })
    }

    @Test
    fun `BackupManager v5 validates round-trips streamingQualityCeilingKey and keeps v2 backward compatibility`() {
        val v5Payload = AmPlayerBackupPayload(
            schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAtEpochMs = 1_700_000_000_000L,
            streamingQualityCeilingKey = AudioQualityTier.HI_RES.wireKey,
        )
        val encodedV5 = BackupManager.encode(v5Payload)
        val decodedV5 = BackupManager.decode(encodedV5).getOrThrow()
        val planV5 = BackupManager.prepareRestorePlan(decodedV5)
        assertEquals(AudioQualityTier.HI_RES, planV5.streamingQualityCeiling)

        val restoredV5 = restoredPlaybackSettings(
            current = PlaybackSettings(streamingQualityCeiling = AudioQualityTier.STANDARD),
            plan = planV5,
        )
        assertEquals(AudioQualityTier.HI_RES, restoredV5.streamingQualityCeiling)

        // Legacy payload without streamingQualityCeilingKey preserves current value cleanly.
        val legacyPayload = v5Payload.copy(streamingQualityCeilingKey = null)
        val planLegacy = BackupManager.prepareRestorePlan(legacyPayload)
        assertNull(planLegacy.streamingQualityCeiling)
        val restoredLegacy = restoredPlaybackSettings(
            current = PlaybackSettings(streamingQualityCeiling = AudioQualityTier.HIGH),
            plan = planLegacy,
        )
        assertEquals(AudioQualityTier.HIGH, restoredLegacy.streamingQualityCeiling)

        // V2 downgrade strips streamingQualityCeilingKey cleanly.
        val downgradedV2 = (BackupManager.assessV2Export(v5Payload) as V2ExportAssessment.Lossless).payload
        assertNull(downgradedV2.streamingQualityCeilingKey)
    }
}
