package com.amplayer.navidrome.core.playback.stream

import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class PlaybackFailureDiagnosticsTest {
    @Test
    fun recordsCodeCauseTypesAndAudioFormatWithoutMessagesOrIdentifyingMetadata() {
        val error = DiagnosticPlaybackException(
            "https://private.test/file?token=secret", IOException("/sdcard/private/file.flac"),
        )
        val format = Format.Builder().setId("private-id").setLabel("private-label")
            .setSampleMimeType("audio/flac").setSampleRate(96_000).setChannelCount(2).build()
        val diagnostic = playbackFailureDetails("preload", error, format)
        assertTrue("2000(ERROR_CODE_IO_UNSPECIFIED)" in diagnostic)
        assertTrue("DiagnosticPlaybackException -> IOException" in diagnostic)
        assertTrue("format=audio/flac sampleRate=96000 channels=2" in diagnostic)
        assertFalse("private" in diagnostic || "secret" in diagnostic)
        assertEquals("ERROR_CODE_IO_UNSPECIFIED", error.safePlaybackMessage())
    }

    private class DiagnosticPlaybackException(message: String, cause: Throwable) : PlaybackException(
        message, cause, ERROR_CODE_IO_UNSPECIFIED, android.os.Bundle.EMPTY, 0L,
    )
}
