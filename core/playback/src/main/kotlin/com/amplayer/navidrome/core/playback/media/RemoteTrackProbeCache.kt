package com.amplayer.navidrome.core.playback.media

import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/** The protocol has no revision field for Song. Bound the lifetime even for an identical file fingerprint. */
internal data class ProbeSourceVersion(
    val server: String, val id: String, val path: String?, val size: Long, val duration: Long,
    val format: String?, val mime: String?, val sampleRate: Int?, val bits: Int?, val channels: Int?,
) {
    constructor(song: Song) : this(song.serverId.value, song.id, song.path, song.sizeBytes, song.durationMs,
        song.suffix, song.contentType, song.samplingRateHz, song.bitDepth, song.channelCount)
}

internal class RemoteTrackProbeCache(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private class Flight(val result: Deferred<List<AudioTrackInfo>>, var readers: Int = 0)
    private data class Entry(val tracks: List<AudioTrackInfo>, val expiresAt: Long)
    private val flights = mutableMapOf<ProbeSourceVersion, Flight>()
    private val cache = LinkedHashMap<ProbeSourceVersion, Entry>(16, 0.75f, true)

    suspend fun get(version: ProbeSourceVersion, probe: suspend () -> List<AudioTrackInfo>): List<AudioTrackInfo> {
        val flight = synchronized(this) {
            cache[version]?.takeIf { clockMs() < it.expiresAt }?.let { return it.tracks }
            flights.getOrPut(version) { Flight(scope.async(start = CoroutineStart.LAZY) { probe() }) }
                .also { it.readers++ }
        }
        try {
            val tracks = flight.result.await()
            synchronized(this) {
                val ttl = if (tracks.isEmpty()) 30_000L else 600_000L
                cache[version] = Entry(tracks, clockMs() + ttl)
                if (cache.size > 128) cache.remove(cache.entries.first().key)
            }
            return tracks
        } finally {
            synchronized(this) {
                if (--flight.readers == 0) {
                    flights.remove(version)
                    flight.result.cancel()
                }
            }
        }
    }
}
