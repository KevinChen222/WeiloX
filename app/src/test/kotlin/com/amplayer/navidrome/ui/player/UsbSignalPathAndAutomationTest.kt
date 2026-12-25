package com.amplayer.navidrome.ui.player

import android.media.AudioDeviceInfo
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.AppAutomationStateProvider
import com.amplayer.navidrome.automation.diagnostics.UsbAudioDiagnosticsSource
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.OutputBackendKind
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.UsbExclusiveConnectionState
import com.amplayer.navidrome.core.playback.PlaybackAudioInput
import com.amplayer.navidrome.core.playback.PlaybackAudioOutput
import com.amplayer.navidrome.core.playback.PlaybackAudioTelemetry
import com.amplayer.navidrome.core.playback.PlaybackOutputDevice
import com.amplayer.navidrome.core.playback.PlaybackPcmEncoding
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.usb.UsbAudioDiagnosticsBridge
import com.amplayer.navidrome.core.playback.usb.UsbFallbackReason
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbSignalPathAndAutomationTest {

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
        UsbAudioDiagnosticsBridge.resetForTest()
    }

    private fun dsdSong(id: String = "dsd-1", rateHz: Int = 2_822_400): Song = Song(
        id = id,
        serverId = ServerId("local:music"),
        title = "DSD Track",
        displayArtist = "Artist",
        suffix = "dsf",
        contentType = "audio/dsf",
        bitDepth = 1,
        samplingRateHz = rateHz,
        channelCount = 2,
    )

    @Test
    fun signalPathDisplaysAllFourUsbAndSystemModesAndExactFallbackReasons() {
        val song = dsdSong()
        val item = PlaybackQueueItem(queueItemId = "q-1", song = song, section = QueueSection.CURRENT, originalIndex = 0)
        val baseState = PlaybackUiState(
            currentSong = song,
            queueSnapshot = PlaybackQueueSnapshot(items = persistentListOf(item), currentIndex = 0),
            usbExclusiveEnabled = true,
            usbExclusiveState = UsbExclusiveConnectionState.PLAYING,
        )
        val usbDevice = PlaybackOutputDevice(
            type = AudioDeviceInfo.TYPE_USB_DEVICE,
            productName = "Reference DAC",
            category = AudioDeviceCategory.USB_DAC,
            backendKind = OutputBackendKind.USB_EXCLUSIVE,
        )

        // 1. USB Exclusive · Native DSD
        val nativeTelemetry = PlaybackAudioTelemetry(
            queueItemId = "q-1",
            input = PlaybackAudioInput(mimeType = "audio/dsd", sampleRateHz = 2_822_400, channelCount = 2, bitDepth = 1),
            isSourceOriginal = true,
            dsdDeliveryMode = DsdDeliveryMode.NATIVE_DSD,
            backendKind = OutputBackendKind.USB_EXCLUSIVE,
            usbExclusiveActive = true,
            usbBitPerfect = true,
            usbDacLockStatusKnown = true,
        )
        val nativeSummary = checkNotNull(resolveDsdSignalPathSummary(song, baseState, usbDevice, nativeTelemetry, null))
        assertEquals(R.string.signal_dsd_backend_usb_native, nativeSummary.outputBackend.resource)
        assertEquals(R.string.signal_dsd_downstream_usb_native, nativeSummary.downstreamStatus.resource)
        assertFalse(nativeSummary.downstreamMixerUnknown)
        assertNull(nativeSummary.fallbackReason)
        assertTrue(nativeSummary.showUsbQuickActions)

        // 2. USB Exclusive · DoP (honest DAC lock status unknown + carrier/bit width)
        val dopOut = PlaybackAudioOutput(176_400, 2, PlaybackPcmEncoding.PCM_24_BIT)
        val dopTelemetry = nativeTelemetry.copy(
            dsdDeliveryMode = DsdDeliveryMode.DOP,
            output = dopOut,
            usbDacLockStatusKnown = false,
        )
        val dopSummary = checkNotNull(resolveDsdSignalPathSummary(song, baseState, usbDevice, dopTelemetry, dopOut))
        assertEquals(R.string.signal_dsd_backend_usb_dop, dopSummary.outputBackend.resource)
        assertEquals(R.string.signal_dsd_processing_dop, dopSummary.processing.resource)
        assertEquals(listOf("176.4 kHz · 24-bit"), dopSummary.processing.args)
        assertEquals(R.string.signal_dsd_downstream_usb_dop_unknown, dopSummary.downstreamStatus.resource)
        assertTrue(dopSummary.downstreamMixerUnknown)
        assertEquals(R.string.signal_dsd_reason_usb_dop_sent_unknown, dopSummary.fallbackReason?.resource)

        // 3. USB Exclusive · PCM with exact fallback reasons
        val pcmOut = PlaybackAudioOutput(88_200, 2, PlaybackPcmEncoding.PCM_32_BIT)
        val unverified = checkNotNull(
            resolveDsdSignalPathSummary(
                song,
                baseState,
                usbDevice,
                nativeTelemetry.copy(
                    dsdDeliveryMode = DsdDeliveryMode.DSD_TO_PCM,
                    usbBitPerfect = false,
                    dopFallbackReason = "DAC unverified for DoP",
                ),
                pcmOut,
            ),
        )
        assertEquals(R.string.signal_dsd_backend_usb_pcm, unverified.outputBackend.resource)
        assertEquals("dac_unverified_for_dop", unverified.fallbackReasonCode)
        assertEquals(R.string.signal_dsd_reason_dac_unverified_dop, unverified.fallbackReason?.resource)

        val missingRate = checkNotNull(
            resolveDsdSignalPathSummary(
                song,
                baseState,
                usbDevice,
                nativeTelemetry.copy(
                    dsdDeliveryMode = DsdDeliveryMode.DSD_TO_PCM,
                    usbBitPerfect = false,
                    dopFallbackReason = "Device does not support 352.8 kHz",
                ),
                pcmOut,
            ),
        )
        assertEquals(R.string.signal_dsd_reason_usb_rate_unsupported, missingRate.fallbackReason?.resource)
        assertEquals(listOf("352.8 kHz"), missingRate.fallbackReason?.args)

        val eqConverted = checkNotNull(
            resolveDsdSignalPathSummary(
                song,
                baseState,
                usbDevice,
                nativeTelemetry.copy(
                    dsdDeliveryMode = DsdDeliveryMode.DSD_TO_PCM,
                    usbBitPerfect = false,
                    dopFallbackReason = "EQ enabled; converted to PCM",
                ),
                pcmOut,
            ),
        )
        assertEquals(R.string.signal_dsd_reason_usb_eq_pcm, eqConverted.fallbackReason?.resource)

        val busy = checkNotNull(
            resolveDsdSignalPathSummary(
                song,
                baseState.copy(usbExclusiveState = UsbExclusiveConnectionState.BUSY_BY_OTHER_APP),
                usbDevice.copy(backendKind = OutputBackendKind.AUDIOTRACK),
                nativeTelemetry.copy(
                    dsdDeliveryMode = DsdDeliveryMode.DSD_TO_PCM,
                    backendKind = OutputBackendKind.AUDIOTRACK,
                    usbExclusiveActive = false,
                ),
                pcmOut,
            ),
        )
        assertEquals(R.string.signal_dsd_reason_usb_busy, busy.fallbackReason?.resource)

        // 4. Stale telemetry cleared immediately on track switch
        val nextFlac = Song(id = "flac-2", serverId = ServerId("local:music"), title = "FLAC", displayArtist = "A", suffix = "flac")
        val switchedState = baseState.copy(
            currentSong = nextFlac,
            queueSnapshot = PlaybackQueueSnapshot(
                items = persistentListOf(PlaybackQueueItem("q-2", nextFlac, QueueSection.CURRENT, 0)),
                currentIndex = 0,
            ),
        )
        assertNull(resolveDsdSignalPathSummary(nextFlac, switchedState, usbDevice, nativeTelemetry, null))
    }

    @Test
    fun automationTargetsStateExtrasAndRedactedL2DiagnosticsAreWired() {
        val contributor = SettingsAutomationContributor()
        val targets = contributor.targets().associateBy { it.id }

        assertNotNull(targets[SettingsAutomationContributor.TARGET_USB_EXCLUSIVE_TOGGLE])
        assertEquals("switch", targets[SettingsAutomationContributor.TARGET_USB_EXCLUSIVE_TOGGLE]?.type)

        val picker = targets[SettingsAutomationContributor.TARGET_USB_DEVICE_PICKER]
        assertNotNull(picker)
        assertEquals("button", picker?.type)
        assertTrue("USB device picker MUST be protectedFromMutation", picker?.protectedFromMutation == true)

        assertNotNull(targets[SettingsAutomationContributor.TARGET_USB_RELEASE])
        assertEquals("button", targets[SettingsAutomationContributor.TARGET_USB_RELEASE]?.type)

        val dsdMode = targets[SettingsAutomationContributor.TARGET_DSD_MODE]
        assertNotNull(dsdMode)
        assertTrue("set_option" in dsdMode!!.supportedActions)
        assertEquals(
            listOf("auto", "prefer_native_dsd", "prefer_dop", "always_pcm"),
            dsdMode.params.first().allowedValues,
        )

        assertNotNull(targets[SettingsAutomationContributor.TARGET_PAUSE_ON_DIRECT_FAIL])
        assertEquals("switch", targets[SettingsAutomationContributor.TARGET_PAUSE_ON_DIRECT_FAIL]?.type)

        val edges = contributor.edges().associateBy { it.nodeId }
        assertEquals("settings.audio_output", edges[SettingsAutomationContributor.TARGET_USB_EXCLUSIVE_TOGGLE]?.parentId)
        assertEquals("settings.audio_output", edges[SettingsAutomationContributor.TARGET_DSD_MODE]?.parentId)

        // Verify /v1/state extras
        val dsdSong = dsdSong()
        val item = PlaybackQueueItem("q-dsd", dsdSong, QueueSection.CURRENT, 0)
        val stateProvider = AppAutomationStateProvider(
            activeServerIdProvider = { ServerId("local:music") },
            sessionEpochProvider = { 1L },
            playbackStateProvider = {
                PlaybackUiState(
                    currentSong = dsdSong,
                    queueSnapshot = PlaybackQueueSnapshot(persistentListOf(item), 0),
                    dsdOutputMode = DsdOutputMode.PREFER_NATIVE_DSD,
                    usbExclusiveEnabled = true,
                    usbExclusiveState = UsbExclusiveConnectionState.PLAYING,
                    pauseOnDirectOutputFailure = true,
                    audioTelemetry = PlaybackAudioTelemetry(
                        queueItemId = "q-dsd",
                        dsdDeliveryMode = DsdDeliveryMode.NATIVE_DSD,
                        backendKind = OutputBackendKind.USB_EXCLUSIVE,
                    ),
                )
            },
            currentRouteProvider = { "settings.audio_output" },
        )
        val extras = stateProvider.currentHostState().extras
        assertEquals("playing", extras[AppAutomationStateProvider.EXTRA_USB_EXCLUSIVE_STATE])
        assertEquals("prefer_native_dsd", extras[AppAutomationStateProvider.EXTRA_DSD_OUTPUT_MODE_PREFERENCE])
        assertEquals("true", extras[AppAutomationStateProvider.EXTRA_PAUSE_ON_DIRECT_OUTPUT_FAILURE])
        assertEquals("native_dsd", extras[AppAutomationStateProvider.EXTRA_DSD_DELIVERY_MODE])
        assertEquals("usb_exclusive", extras[AppAutomationStateProvider.EXTRA_OUTPUT_BACKEND_KIND])

        // Verify L2 UsbAudioDiagnosticsSource gating & zero-PII redaction
        val diagSource = UsbAudioDiagnosticsSource()
        UsbAudioDiagnosticsBridge.recordState(
            state = UsbExclusiveConnectionState.ERROR,
            deviceKey = "usb:20b1:3008:uac2",
            reason = UsbFallbackReason.USB_DISCONNECTED,
            detail = "serial=998877 /data/user/0/secret.dsf https://u:p@host/s",
        )
        DiagnosticsGate.reset()
        val gatedOffJson = runBlocking { diagSource.collectSnapshotJson(correlationId = "usb-test-off", maxBytes = 8192) }
        assertTrue(gatedOffJson.contains("\"active\":false"))
        assertFalse(gatedOffJson.contains("usb:20b1:3008:uac2"))

        DiagnosticsGate.enable(DiagnosticsGate.BIT_PLAYBACK)
        val activeJson = runBlocking { diagSource.collectSnapshotJson(correlationId = "usb-test-on", maxBytes = 8192) }
        assertTrue(activeJson.contains("\"active\":true"))
        assertTrue(activeJson.contains("usb:20b1:3008:uac2"))
        assertFalse(activeJson.contains("998877"))
        assertFalse(activeJson.contains("/data/user/0"))
        assertFalse(activeJson.contains("u:p@host"))
    }
}
