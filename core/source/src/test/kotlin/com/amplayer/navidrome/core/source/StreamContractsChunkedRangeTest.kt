package com.amplayer.navidrome.core.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamContractsChunkedRangeTest {

    @Test
    fun resolvedStreamMediaDefaultsAndClampsChunkedRangeFields() {
        val defaultStream = ResolvedStreamMedia(uri = "https://cdn.example.test/track.flac")
        assertNull(defaultStream.preferChunkedRange)
        assertNull(defaultStream.chunkSizeBytes)
        assertEquals(ResolvedStreamMedia.DEFAULT_CHUNKED_RANGE_BYTES, defaultStream.effectiveChunkSizeBytes)

        val tiny = defaultStream.copy(preferChunkedRange = true, chunkSizeBytes = 16_384L)
        assertEquals(ResolvedStreamMedia.MIN_CHUNKED_RANGE_BYTES, tiny.effectiveChunkSizeBytes)

        val huge = defaultStream.copy(preferChunkedRange = true, chunkSizeBytes = 64L * 1024L * 1024L)
        assertEquals(ResolvedStreamMedia.MAX_CHUNKED_RANGE_BYTES, huge.effectiveChunkSizeBytes)

        val exact = defaultStream.copy(preferChunkedRange = false, chunkSizeBytes = 524_288L)
        assertEquals(false, exact.preferChunkedRange)
        assertEquals(524_288L, exact.effectiveChunkSizeBytes)
    }

    @Test
    fun pluginSandboxKeepAliveFunctionalInterfaceInvokesCallback() {
        val states = mutableListOf<Boolean>()
        val keepAlive = PluginSandboxKeepAlive { active -> states.add(active) }
        keepAlive.setPluginPlaybackActive(true)
        keepAlive.setPluginPlaybackActive(false)
        assertEquals(listOf(true, false), states)
        assertTrue(states.size == 2)
    }
}
