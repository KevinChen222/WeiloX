package com.amplayer.navidrome.core.playback.media

import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.dao.RemoteTrackProbeDao
import com.amplayer.navidrome.core.database.entity.RemoteTrackProbeEntity
import com.amplayer.navidrome.core.model.CacheCompleteness
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isCacheTimestampFresh
import com.amplayer.navidrome.core.playback.media.probe.AudioCodec
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackProfile
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/** The protocol has no revision field for Song. Bound the lifetime even for an identical file fingerprint. */
internal data class ProbeSourceVersion(
    val server: String,
    val id: String,
    val path: String?,
    val size: Long,
    val duration: Long,
    val format: String?,
    val mime: String?,
    val sampleRate: Int?,
    val bits: Int?,
    val channels: Int?,
) {
    constructor(song: Song) : this(
        song.serverId.value,
        song.id,
        song.path,
        song.sizeBytes,
        song.durationMs,
        song.suffix,
        song.contentType,
        song.samplingRateHz,
        song.bitDepth,
        song.channelCount,
    )

    fun fingerprint(): String = buildString {
        append(server).append('|')
        append(id).append('|')
        append(path.orEmpty()).append('|')
        append(size).append('|')
        append(duration).append('|')
        append(format.orEmpty()).append('|')
        append(mime.orEmpty()).append('|')
        append(sampleRate?.toString().orEmpty()).append('|')
        append(bits?.toString().orEmpty()).append('|')
        append(channels?.toString().orEmpty())
    }
}

internal sealed interface RemoteProbeOutcome {
    data class Supported(val tracks: List<AudioTrackInfo>) : RemoteProbeOutcome
    data object Unsupported : RemoteProbeOutcome
    data object TransientFailure : RemoteProbeOutcome
}

internal class RemoteTrackProbeCache(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wallClockMs: () -> Long = System::currentTimeMillis,
    private val probeDao: RemoteTrackProbeDao? = null,
    private val otherCacheRepository: OtherCacheRepository? = null,
    private val ttlProvider: (CacheResourceKind) -> Long = CacheRuntimePolicy::ttlMs,
) {
    private class Flight(val result: Deferred<RemoteProbeOutcome>, var readers: Int = 0)
    private data class Entry(val tracks: List<AudioTrackInfo>, val expiresAt: Long, val generation: Long)

    private val flights = mutableMapOf<ProbeSourceVersion, Flight>()
    private val cache = LinkedHashMap<ProbeSourceVersion, Entry>(16, 0.75f, true)
    private var lastObservedGeneration: Long = currentClearGeneration()

    suspend fun get(
        version: ProbeSourceVersion,
        probe: suspend () -> List<AudioTrackInfo>,
    ): List<AudioTrackInfo> = getOutcome(version) {
        try {
            val tracks = probe()
            if (tracks.isNotEmpty()) {
                RemoteProbeOutcome.Supported(tracks)
            } else {
                RemoteProbeOutcome.Unsupported
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            RemoteProbeOutcome.TransientFailure
        }
    }

    suspend fun getOutcome(
        version: ProbeSourceVersion,
        probe: suspend () -> RemoteProbeOutcome,
    ): List<AudioTrackInfo> {
        val currentGen = syncGeneration()
        synchronized(this) {
            cache[version]?.takeIf { it.generation == currentGen && clockMs() < it.expiresAt }?.let {
                return it.tracks
            }
        }

        // Check persistent Room cache when configured for remote servers.
        val persisted = readFreshPersistedEntry(version, currentGen)
        if (persisted != null) {
            return persisted
        }

        val startGen = currentClearGeneration()
        val flight = synchronized(this) {
            val activeGen = syncGenerationLocked()
            cache[version]?.takeIf { it.generation == activeGen && clockMs() < it.expiresAt }?.let {
                return it.tracks
            }
            flights.getOrPut(version) {
                Flight(scope.async(start = CoroutineStart.LAZY) { probe() })
            }.also { it.readers++ }
        }
        try {
            val outcome = flight.result.await()
            val tracks = when (outcome) {
                is RemoteProbeOutcome.Supported -> outcome.tracks
                RemoteProbeOutcome.Unsupported -> emptyList()
                RemoteProbeOutcome.TransientFailure -> emptyList()
            }
            cacheAndPersistOutcome(version, outcome, startGen)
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

    private suspend fun readFreshPersistedEntry(
        version: ProbeSourceVersion,
        currentGen: Long,
    ): List<AudioTrackInfo>? {
        val dao = probeDao ?: return null
        if (version.server.isBlank() || version.server.startsWith(ServerId.LOCAL_PREFIX)) return null
        val entity = dao.getBySongId(version.server, version.id) ?: return null
        if (entity.sourceFingerprint != version.fingerprint()) return null

        val kind = if (entity.isSupported) {
            CacheResourceKind.REMOTE_TRACK_PROBE
        } else {
            CacheResourceKind.REMOTE_TRACK_PROBE_UNSUPPORTED
        }
        val ttlMs = ttlProvider(kind)
        val nowWall = wallClockMs()
        if (!isCacheTimestampFresh(entity.validatedAtEpochMs, nowWall, ttlMs)) return null

        val tracks = if (entity.isSupported) {
            AudioTrackProbeJson.decode(entity.payloadJson)?.takeIf { it.isNotEmpty() } ?: return null
        } else {
            emptyList()
        }

        // Touch LRU access time only; never extend validatedAtEpochMs on read hits.
        dao.touchAccessed(version.server, version.id, nowWall)
        otherCacheRepository?.touchAccessed(
            serverId = ServerId(version.server),
            kind = kind,
            resourceId = version.id,
        )

        val remainingMs = (ttlMs - (nowWall - entity.validatedAtEpochMs))
            .coerceIn(1L, MAX_MEMORY_TTL_MS)
        synchronized(this) {
            if (currentClearGeneration() == currentGen) {
                putMemoryLocked(version, tracks, clockMs() + remainingMs, currentGen)
            }
        }
        return tracks
    }

    private suspend fun cacheAndPersistOutcome(
        version: ProbeSourceVersion,
        outcome: RemoteProbeOutcome,
        startGen: Long,
    ) {
        val activeGen = currentClearGeneration()
        if (activeGen != startGen) {
            syncGeneration()
            return
        }
        val isRemoteServer = version.server.isNotBlank() && !version.server.startsWith(ServerId.LOCAL_PREFIX)

        when (outcome) {
            is RemoteProbeOutcome.Supported -> {
                val memTtl = if (probeDao == null) {
                    LEGACY_MEMORY_SUPPORTED_TTL_MS
                } else {
                    ttlProvider(CacheResourceKind.REMOTE_TRACK_PROBE).coerceIn(1L, MAX_MEMORY_TTL_MS)
                }
                synchronized(this) {
                    putMemoryLocked(version, outcome.tracks, clockMs() + memTtl, activeGen)
                }
                if (probeDao != null && isRemoteServer) {
                    val payloadJson = AudioTrackProbeJson.encode(outcome.tracks)
                    val fingerprint = version.fingerprint()
                    val approxBytes = (
                        payloadJson.toByteArray(Charsets.UTF_8).size +
                            fingerprint.toByteArray(Charsets.UTF_8).size + 128
                        ).toLong()
                    val nowWall = wallClockMs()
                    if (currentClearGeneration() != startGen) return
                    probeDao.upsert(
                        RemoteTrackProbeEntity(
                            serverId = version.server,
                            songId = version.id,
                            sourceFingerprint = fingerprint,
                            payloadJson = payloadJson,
                            isSupported = true,
                            validatedAtEpochMs = nowWall,
                            lastAccessedAtEpochMs = nowWall,
                            approxBytes = approxBytes,
                        ),
                    )
                    otherCacheRepository?.markValidated(
                        serverId = ServerId(version.server),
                        kind = CacheResourceKind.REMOTE_TRACK_PROBE,
                        resourceId = version.id,
                        completeness = CacheCompleteness.FULL,
                        approxBytes = approxBytes,
                        expectedGeneration = startGen,
                    )
                }
            }

            RemoteProbeOutcome.Unsupported -> {
                val memTtl = if (probeDao == null) {
                    LEGACY_MEMORY_NEGATIVE_TTL_MS
                } else {
                    ttlProvider(CacheResourceKind.REMOTE_TRACK_PROBE_UNSUPPORTED).coerceIn(1L, MAX_MEMORY_TTL_MS)
                }
                synchronized(this) {
                    putMemoryLocked(version, emptyList(), clockMs() + memTtl, activeGen)
                }
                if (probeDao != null && isRemoteServer) {
                    val fingerprint = version.fingerprint()
                    val approxBytes = (fingerprint.toByteArray(Charsets.UTF_8).size + 130).toLong()
                    val nowWall = wallClockMs()
                    if (currentClearGeneration() != startGen) return
                    probeDao.upsert(
                        RemoteTrackProbeEntity(
                            serverId = version.server,
                            songId = version.id,
                            sourceFingerprint = fingerprint,
                            payloadJson = "[]",
                            isSupported = false,
                            validatedAtEpochMs = nowWall,
                            lastAccessedAtEpochMs = nowWall,
                            approxBytes = approxBytes,
                        ),
                    )
                    otherCacheRepository?.markValidated(
                        serverId = ServerId(version.server),
                        kind = CacheResourceKind.REMOTE_TRACK_PROBE_UNSUPPORTED,
                        resourceId = version.id,
                        completeness = CacheCompleteness.EMPTY_CONFIRMED,
                        approxBytes = approxBytes,
                        expectedGeneration = startGen,
                    )
                }
            }

            RemoteProbeOutcome.TransientFailure -> {
                // Transient network errors get a short 60s in-memory cooldown only; never persisted.
                synchronized(this) {
                    putMemoryLocked(
                        version = version,
                        tracks = emptyList(),
                        expiresAt = clockMs() + TRANSIENT_FAILURE_COOLDOWN_MS,
                        generation = activeGen,
                    )
                }
                if (isRemoteServer) {
                    otherCacheRepository?.markAttemptFailed(
                        serverId = ServerId(version.server),
                        kind = CacheResourceKind.REMOTE_TRACK_PROBE,
                        resourceId = version.id,
                        retryAfterMs = TRANSIENT_FAILURE_COOLDOWN_MS,
                    )
                }
            }
        }
    }

    private fun currentClearGeneration(): Long = otherCacheRepository?.currentGeneration() ?: 0L

    private fun syncGeneration(): Long = synchronized(this) { syncGenerationLocked() }

    private fun syncGenerationLocked(): Long {
        val current = currentClearGeneration()
        if (current != lastObservedGeneration) {
            cache.clear()
            lastObservedGeneration = current
        }
        return current
    }

    private fun putMemoryLocked(
        version: ProbeSourceVersion,
        tracks: List<AudioTrackInfo>,
        expiresAt: Long,
        generation: Long,
    ) {
        cache[version] = Entry(tracks = tracks, expiresAt = expiresAt, generation = generation)
        if (cache.size > MAX_MEMORY_ENTRIES) {
            cache.remove(cache.entries.first().key)
        }
    }

    companion object {
        internal const val LEGACY_MEMORY_NEGATIVE_TTL_MS: Long = 30_000L
        internal const val LEGACY_MEMORY_SUPPORTED_TTL_MS: Long = 600_000L
        internal const val TRANSIENT_FAILURE_COOLDOWN_MS: Long = 60_000L
        private const val MAX_MEMORY_TTL_MS: Long = 10 * 60_000L
        private const val MAX_MEMORY_ENTRIES: Int = 128
    }
}

/**
 * Self-contained pure-Kotlin JSON codec for [AudioTrackInfo] lists so `:core:playback` needs
 * neither Android's stubbed `org.json` nor extra serialization dependencies in JVM tests.
 */
internal object AudioTrackProbeJson {

    fun encode(tracks: List<AudioTrackInfo>): String = buildString {
        append('[')
        tracks.forEachIndexed { index, track ->
            if (index > 0) append(',')
            append('{')
            appendField("codec", track.codec.name, first = true)
            track.profile?.let { appendField("profile", it.name) }
            track.dolbyAtmos?.let { appendRawField("dolbyAtmos", it.toString()) }
            track.averageBitrateBps?.let { appendRawField("averageBitrateBps", it.toString()) }
            track.sampleRateHz?.let { appendRawField("sampleRateHz", it.toString()) }
            track.channelCount?.let { appendRawField("channelCount", it.toString()) }
            track.bitDepth?.let { appendRawField("bitDepth", it.toString()) }
            track.trackId?.let { appendRawField("trackId", it.toString()) }
            track.trackIndex?.let { appendRawField("trackIndex", it.toString()) }
            track.sampleEntry?.let { appendField("sampleEntry", it) }
            track.sampleMimeType?.let { appendField("sampleMimeType", it) }
            track.channelLayout?.let { appendField("channelLayout", it) }
            append('}')
        }
        append(']')
    }

    fun decode(raw: String): List<AudioTrackInfo>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return runCatching {
            val parser = Parser(trimmed)
            val result = parser.parseTrackArray()
            parser.skipWhitespace()
            if (parser.hasMore()) return null
            result
        }.getOrNull()
    }

    private fun StringBuilder.appendField(name: String, value: String, first: Boolean = false) {
        if (!first) append(',')
        appendJsonString(name)
        append(':')
        appendJsonString(value)
    }

    private fun StringBuilder.appendRawField(name: String, rawValue: String) {
        append(',')
        appendJsonString(name)
        append(':')
        append(rawValue)
    }

    private fun StringBuilder.appendJsonString(value: String) {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append("\\u")
                    append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    private class Parser(private val src: String) {
        private var pos = 0

        fun hasMore(): Boolean = pos < src.length

        fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        fun parseTrackArray(): List<AudioTrackInfo> {
            skipWhitespace()
            expect('[')
            skipWhitespace()
            val out = ArrayList<AudioTrackInfo>()
            if (peek() == ']') {
                pos++
                return out
            }
            while (true) {
                out += parseTrackObject()
                skipWhitespace()
                when (peek()) {
                    ',' -> {
                        pos++
                        skipWhitespace()
                    }
                    ']' -> {
                        pos++
                        return out
                    }
                    else -> error("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun parseTrackObject(): AudioTrackInfo {
            skipWhitespace()
            expect('{')
            skipWhitespace()
            var codec: AudioCodec? = null
            var profile: AudioTrackProfile? = null
            var dolbyAtmos: Boolean? = null
            var averageBitrateBps: Long? = null
            var sampleRateHz: Int? = null
            var channelCount: Int? = null
            var bitDepth: Int? = null
            var trackId: Long? = null
            var trackIndex: Int? = null
            var sampleEntry: String? = null
            var sampleMimeType: String? = null
            var channelLayout: String? = null

            if (peek() == '}') {
                pos++
                error("Missing codec")
            }
            while (true) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                expect(':')
                skipWhitespace()
                when (key) {
                    "codec" -> codec = parseNullableString()?.let { name ->
                        AudioCodec.entries.firstOrNull { it.name == name }
                    }
                    "profile" -> profile = parseNullableString()?.let { name ->
                        AudioTrackProfile.entries.firstOrNull { it.name == name }
                    }
                    "dolbyAtmos" -> dolbyAtmos = parseNullableBoolean()
                    "averageBitrateBps" -> averageBitrateBps = parseNullableLong()
                    "sampleRateHz" -> sampleRateHz = parseNullableInt()
                    "channelCount" -> channelCount = parseNullableInt()
                    "bitDepth" -> bitDepth = parseNullableInt()
                    "trackId" -> trackId = parseNullableLong()
                    "trackIndex" -> trackIndex = parseNullableInt()
                    "sampleEntry" -> sampleEntry = parseNullableString()
                    "sampleMimeType" -> sampleMimeType = parseNullableString()
                    "channelLayout" -> channelLayout = parseNullableString()
                    else -> skipValue()
                }
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return AudioTrackInfo(
                            codec = codec ?: error("Missing codec"),
                            profile = profile,
                            dolbyAtmos = dolbyAtmos,
                            averageBitrateBps = averageBitrateBps,
                            sampleRateHz = sampleRateHz,
                            channelCount = channelCount,
                            bitDepth = bitDepth,
                            trackId = trackId,
                            trackIndex = trackIndex,
                            sampleEntry = sampleEntry,
                            sampleMimeType = sampleMimeType,
                            channelLayout = channelLayout,
                        )
                    }
                    else -> error("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun parseNullableString(): String? = if (consumeNull()) null else parseString()

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) error("Unterminated escape")
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) error("Truncated unicode escape")
                                val hex = src.substring(pos, pos + 4)
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> error("Unknown escape \\$esc")
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            error("Unterminated string")
        }

        private fun parseNullableBoolean(): Boolean? {
            if (consumeNull()) return null
            if (src.startsWith("true", pos)) {
                pos += 4
                return true
            }
            if (src.startsWith("false", pos)) {
                pos += 5
                return false
            }
            error("Expected boolean at $pos")
        }

        private fun parseNullableLong(): Long? {
            if (consumeNull()) return null
            val start = pos
            if (pos < src.length && src[pos] == '-') pos++
            while (pos < src.length && src[pos].isDigit()) pos++
            if (pos == start) error("Expected number at $pos")
            return src.substring(start, pos).toLong()
        }

        private fun parseNullableInt(): Int? = parseNullableLong()?.toInt()

        private fun skipValue() {
            skipWhitespace()
            when (peek()) {
                '"' -> parseString()
                '{' -> {
                    pos++
                    skipWhitespace()
                    if (peek() == '}') {
                        pos++
                        return
                    }
                    while (true) {
                        skipWhitespace()
                        parseString()
                        skipWhitespace()
                        expect(':')
                        skipValue()
                        skipWhitespace()
                        when (peek()) {
                            ',' -> pos++
                            '}' -> {
                                pos++
                                return
                            }
                            else -> error("Invalid object at $pos")
                        }
                    }
                }
                '[' -> {
                    pos++
                    skipWhitespace()
                    if (peek() == ']') {
                        pos++
                        return
                    }
                    while (true) {
                        skipValue()
                        skipWhitespace()
                        when (peek()) {
                            ',' -> pos++
                            ']' -> {
                                pos++
                                return
                            }
                            else -> error("Invalid array at $pos")
                        }
                    }
                }
                else -> {
                    while (pos < src.length && src[pos] !in charArrayOf(',', '}', ']', ' ', '\n', '\r', '\t')) {
                        pos++
                    }
                }
            }
        }

        private fun consumeNull(): Boolean {
            if (src.startsWith("null", pos)) {
                pos += 4
                return true
            }
            return false
        }

        private fun peek(): Char = if (pos < src.length) src[pos] else '\u0000'

        private fun expect(expected: Char) {
            if (pos >= src.length || src[pos] != expected) {
                error("Expected '$expected' at $pos")
            }
            pos++
        }
    }
}
