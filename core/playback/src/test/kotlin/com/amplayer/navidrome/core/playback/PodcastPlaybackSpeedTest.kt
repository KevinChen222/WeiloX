package com.amplayer.navidrome.core.playback

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.amplayer.navidrome.core.model.PODCAST_EPISODE_MEDIA_TYPE
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.dsp.AudioEffectSessionBroadcaster
import com.amplayer.navidrome.core.playback.dsp.AudioEffectsManager
import com.amplayer.navidrome.core.playback.dsp.PlaybackEffectsCoordinator
import com.amplayer.navidrome.core.playback.dsp.ReplayGainAudioProcessor
import java.lang.reflect.Proxy
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@UnstableApi
class PodcastPlaybackSpeedTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val pluginA = ServerId.forPlugin("plugin_a")
    private val pluginB = ServerId.forPlugin("plugin_b")
    private val subsonicServer = ServerId("srv_1")

    private fun musicSong(id: String, serverId: ServerId = subsonicServer): Song = Song(
        id = id,
        serverId = serverId,
        title = "Song $id",
        albumId = "alb_$id",
        albumTitle = "Album $id",
        displayArtist = "Artist",
        durationMs = 200_000L,
    )

    private fun podcastEpisode(
        episodeId: String,
        podcastId: String? = "pod_1",
        podcastTitle: String? = "Night Stories",
        serverId: ServerId = pluginA,
        albumId: String? = podcastId,
        albumTitle: String? = podcastTitle,
    ): Song {
        val fields = buildList {
            add(""""__weiloxMediaType":"$PODCAST_EPISODE_MEDIA_TYPE"""")
            add(""""mediaType":"$PODCAST_EPISODE_MEDIA_TYPE"""")
            add(""""episodeId":"$episodeId"""")
            if (podcastId != null) add(""""podcastId":"$podcastId"""")
            if (podcastTitle != null) add(""""podcastTitle":"$podcastTitle"""")
        }
        return Song(
            id = "ep_$episodeId",
            serverId = serverId,
            title = "Episode $episodeId",
            albumId = albumId,
            albumTitle = albumTitle,
            displayArtist = "Host",
            durationMs = 1_800_000L,
            sourcePayloadJson = "{${fields.joinToString(",")}}",
        )
    }

    @Test
    fun resolvePodcastSpeedKey_scopesByServerAndHandlesFallbacks() {
        assertNull(resolvePodcastSpeedKey(null))
        assertNull(resolvePodcastSpeedKey(musicSong("m1")))

        val ep1 = podcastEpisode(episodeId = "101", podcastId = "show_42", serverId = pluginA)
        val ep2 = podcastEpisode(episodeId = "102", podcastId = "show_42", serverId = pluginA)
        val otherPluginSameId = podcastEpisode(episodeId = "101", podcastId = "show_42", serverId = pluginB)
        val otherShow = podcastEpisode(episodeId = "201", podcastId = "show_99", serverId = pluginA)

        val keyEp1 = resolvePodcastSpeedKey(ep1)
        val keyEp2 = resolvePodcastSpeedKey(ep2)
        val keyPluginB = resolvePodcastSpeedKey(otherPluginSameId)
        val keyOtherShow = resolvePodcastSpeedKey(otherShow)

        assertEquals("plugin:plugin_a|show:show_42", keyEp1)
        assertEquals(keyEp1, keyEp2)
        assertNotEquals(keyEp1, keyPluginB)
        assertEquals("plugin:plugin_b|show:show_42", keyPluginB)
        assertNotEquals(keyEp1, keyOtherShow)

        // Fallback to podcastTitle when podcastId and albumId are empty
        val titleFallback1 = podcastEpisode(
            episodeId = "301",
            podcastId = "",
            podcastTitle = "Bedtime Tales",
            albumId = null,
            albumTitle = null,
        )
        val titleFallback2 = podcastEpisode(
            episodeId = "302",
            podcastId = null,
            podcastTitle = "Bedtime Tales",
            albumId = null,
            albumTitle = null,
        )
        assertEquals("plugin:plugin_a|title:Bedtime Tales", resolvePodcastSpeedKey(titleFallback1))
        assertEquals(resolvePodcastSpeedKey(titleFallback1), resolvePodcastSpeedKey(titleFallback2))

        // Last-resort episode fallback when both podcastId and podcastTitle are missing
        val episodeFallback = podcastEpisode(
            episodeId = "404",
            podcastId = null,
            podcastTitle = null,
            albumId = null,
            albumTitle = null,
        )
        assertEquals("plugin:plugin_a|ep:404", resolvePodcastSpeedKey(episodeFallback))
    }

    @Test
    fun codec_roundTripsSpecialCharactersSkipsMalformedAndEnforcesLruCap() {
        assertEquals(emptyMap<String, Float>(), PerPodcastPlaybackSpeedCodec.decode(null))
        assertEquals(emptyMap<String, Float>(), PerPodcastPlaybackSpeedCodec.decode(""))

        val specialKeys = linkedMapOf(
            "plugin:a|show:id=1%20\nline" to 0.75f,
            "plugin:b|title:Radio=100%\r\nLive" to 1.53f, // sanitized to 1.55
            "plugin:c|show:unicode-pod" to 2.0f,
        )
        val encoded = PerPodcastPlaybackSpeedCodec.encode(specialKeys)
        val decoded = PerPodcastPlaybackSpeedCodec.decode(encoded)
        assertEquals(3, decoded.size)
        assertEquals(0.75f, decoded["plugin:a|show:id=1%20\nline"]!!, 1e-4f)
        assertEquals(1.55f, decoded["plugin:b|title:Radio=100%\r\nLive"]!!, 1e-4f)
        assertEquals(2.0f, decoded["plugin:c|show:unicode-pod"]!!, 1e-4f)

        // Malformed lines are skipped without dropping valid entries
        val mixed = listOf(
            "bad_line_without_equals",
            "=1.25",
            "plugin:ok|show:1=1.25",
            "plugin:bad_escape%ZZ|show:2=1.5",
            "plugin:nan|show:3=not_a_float",
            "plugin:ok|show:4=0.8",
        ).joinToString("\n")
        val parsed = PerPodcastPlaybackSpeedCodec.decode(mixed)
        assertEquals(2, parsed.size)
        assertEquals(1.25f, parsed["plugin:ok|show:1"]!!, 1e-4f)
        assertEquals(0.8f, parsed["plugin:ok|show:4"]!!, 1e-4f)

        // LRU cap at 128 entries: inserting 135 drops oldest 7, refreshing oldest keeps it
        var map: Map<String, Float> = emptyMap()
        for (i in 0 until 128) {
            map = upsertPerPodcastPlaybackSpeed(map, "plugin:p|show:$i", 1.25f)
        }
        // Refresh show:0 so it moves to MRU tail
        map = upsertPerPodcastPlaybackSpeed(map, "plugin:p|show:0", 0.85f)
        for (i in 128 until 135) {
            map = upsertPerPodcastPlaybackSpeed(map, "plugin:p|show:$i", 1.5f)
        }
        assertEquals(MAX_PER_PODCAST_SPEED_ENTRIES, map.size)
        assertTrue("Refreshed MRU entry must survive eviction", "plugin:p|show:0" in map)
        assertEquals(0.85f, map["plugin:p|show:0"]!!, 1e-4f)
        for (evicted in 1..7) {
            assertFalse("Oldest entry show:$evicted should be evicted", "plugin:p|show:$evicted" in map)
        }
        assertTrue("Newest entry must exist", "plugin:p|show:134" in map)
    }

    @Test
    fun dataStoreRepository_persistsPerPodcastSpeedAndAtomicEnableWithGlobalRestore() = runTest {
        val file = tempFolder.newFile("podcast_speeds.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { file },
        )
        val repo = DataStorePlaybackSettingsRepository(dataStore)
        val keyA = "plugin:p|show:a"
        val keyB = "plugin:p|show:b=special%1"

        assertTrue(repo.settings.first().perPodcastPlaybackSpeeds.isEmpty())

        // Simulate adjust-first-then-toggle-ON atomic write: global had been 0.85f, now restored to 1.0f while A gets 0.85f
        repo.updatePlaybackSpeed(0.85f)
        repo.enablePodcastPlaybackSpeed(podcastKey = keyA, speed = 0.85f, restoredGlobalSpeed = 1.0f)

        val afterEnable = repo.settings.first()
        assertEquals(1.0f, afterEnable.playbackSpeed, 1e-4f)
        assertEquals(0.85f, afterEnable.perPodcastPlaybackSpeeds[keyA]!!, 1e-4f)

        // Update podcast A and add podcast B without affecting global speed
        repo.updatePodcastPlaybackSpeed(keyA, 1.37f) // sanitized to 1.35f
        repo.updatePodcastPlaybackSpeed(keyB, 2.0f)
        val afterUpdate = repo.settings.first()
        assertEquals(1.0f, afterUpdate.playbackSpeed, 1e-4f)
        assertEquals(1.35f, afterUpdate.perPodcastPlaybackSpeeds[keyA]!!, 1e-4f)
        assertEquals(2.0f, afterUpdate.perPodcastPlaybackSpeeds[keyB]!!, 1e-4f)

        // Remove podcast A
        repo.removePodcastPlaybackSpeed(keyA)
        val afterRemove = repo.settings.first()
        assertFalse(keyA in afterRemove.perPodcastPlaybackSpeeds)
        assertEquals(2.0f, afterRemove.perPodcastPlaybackSpeeds[keyB]!!, 1e-4f)

        // Malformed stored payload degrades gracefully without breaking settings flow
        dataStore.edit { prefs ->
            prefs[stringPreferencesKey("per_podcast_playback_speeds_v1")] =
                "corrupt_line\n$keyA=1.25\nbad%2=1.5\n"
        }
        val recovered = repo.settings.first()
        assertEquals(1, recovered.perPodcastPlaybackSpeeds.size)
        assertEquals(1.25f, recovered.perPodcastPlaybackSpeeds[keyA]!!, 1e-4f)

        // updateSettings round-trips perPodcastPlaybackSpeeds cleanly
        repo.updateSettings { it.withPodcastPlaybackSpeed(keyB, 0.75f) }
        val roundTripped = repo.settings.first()
        assertEquals(1.25f, roundTripped.perPodcastPlaybackSpeeds[keyA]!!, 1e-4f)
        assertEquals(0.75f, roundTripped.perPodcastPlaybackSpeeds[keyB]!!, 1e-4f)
    }

    @Test
    fun effectsCoordinator_appliesPerPodcastSpeedOnAttachUpdateTrackSwitchAndDirectBypass() = runTest {
        val eq = AudioEffectsManager(
            sessionBroadcaster = object : AudioEffectSessionBroadcaster {
                override fun openSession(audioSessionId: Int) = Unit
                override fun closeSession(audioSessionId: Int) = Unit
            },
            hardwareFactory = { null },
        )
        val effects = PlaybackEffectsCoordinator(backgroundScope, eq)
        val epA = podcastEpisode(episodeId = "1", podcastId = "pod_a")
        val epB = podcastEpisode(episodeId = "2", podcastId = "pod_b")
        val song = musicSong("m1")
        val keyA = resolvePodcastSpeedKey(epA)!!

        val settings = PlaybackSettings(
            playbackSpeed = 1.0f,
            perPodcastPlaybackSpeeds = mapOf(keyA to 0.8f),
            lockPitch = true,
        )
        val snapshotPodA = PlaybackQueueSnapshot(
            items = persistentListOf(
                PlaybackQueueItem("q0", epA, QueueSection.CURRENT, 0),
                PlaybackQueueItem("q1", song, QueueSection.CONTINUATION, 1),
                PlaybackQueueItem("q2", epB, QueueSection.CONTINUATION, 2),
            ),
            currentIndex = 0,
        )
        var appliedParams = PlaybackParameters.DEFAULT
        var setCalls = 0
        val player = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getPlaybackParameters" -> appliedParams
                "setPlaybackParameters" -> {
                    appliedParams = args[0] as PlaybackParameters
                    setCalls++
                    Unit
                }
                "getAudioSessionId" -> 10
                "setAudioSessionId", "setVolume", "release" -> Unit
                "isPlaying" -> false
                else -> defaultValue(method.returnType)
            }
        } as ExoPlayer
        val chain = PlayerAudioChain(player = player, replayGain = ReplayGainAudioProcessor())

        effects.updateSettings(settings, snapshotPodA)
        effects.attach(chain, { chain }, snapshotPodA)
        assertEquals(PlaybackParameters(0.8f, 1.0f), appliedParams)
        assertEquals(0.8f, effects.effectiveSpeed, 1e-4f)

        // Transition to regular song -> reverts to global 1.0x
        val snapshotSong = snapshotPodA.copy(currentIndex = 1)
        assertTrue(effects.applyPlaybackSpeed(snapshotSong))
        assertEquals(PlaybackParameters(1.0f, 1.0f), appliedParams)

        // Transition to un-overridden podcast B -> stays global 1.0x without extra setPlaybackParameters call
        val callsBeforePodB = setCalls
        val snapshotPodB = snapshotPodA.copy(currentIndex = 2)
        assertFalse(effects.applyPlaybackSpeed(snapshotPodB))
        assertEquals(callsBeforePodB, setCalls)

        // Transition back to overridden podcast A -> re-applies 0.8x
        assertTrue(effects.applyPlaybackSpeed(snapshotPodA))
        assertEquals(PlaybackParameters(0.8f, 1.0f), appliedParams)

        // Direct bypass forces 1.0x on player, exiting restores podcast A's 0.8x
        effects.updateSettings(settings.copy(directBypass = true), snapshotPodA)
        assertEquals(PlaybackParameters.DEFAULT, appliedParams)
        effects.updateSettings(settings.copy(directBypass = false), snapshotPodA)
        assertEquals(PlaybackParameters(0.8f, 1.0f), appliedParams)

        effects.detach()
    }

    private fun defaultValue(type: Class<*>): Any? = when (type) {
        Boolean::class.javaPrimitiveType -> false
        Int::class.javaPrimitiveType -> 0
        Long::class.javaPrimitiveType -> 0L
        Float::class.javaPrimitiveType -> 0f
        Double::class.javaPrimitiveType -> 0.0
        else -> null
    }
}
