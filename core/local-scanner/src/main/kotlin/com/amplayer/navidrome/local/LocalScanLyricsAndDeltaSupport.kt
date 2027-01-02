package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.database.CachedLyricsRecord
import com.amplayer.navidrome.core.database.LocalRootScanIndexSnapshot
import com.amplayer.navidrome.core.database.LocalScanAudioCacheRecord
import com.amplayer.navidrome.core.database.LocalScanIndexDelta
import com.amplayer.navidrome.core.database.LocalScanLyricsCacheRecord
import com.amplayer.navidrome.core.database.LocalScanSidecarCacheRecord
import com.amplayer.navidrome.core.database.LyricsCacheRepository
import com.amplayer.navidrome.core.lyrics.data.LyricsTrackSerializer
import com.amplayer.navidrome.core.lyrics.parser.LyricsParseContext
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Hydrates in-memory [LocalScanCache] maps from Room's [LocalRootScanIndexSnapshot], builds
 * atomic [LocalScanIndexDelta] mutations, and performs batched incremental lyrics ingestion
 * with stale `.lrc` / deleted-track cache pruning (never touching `song_lyrics_user_offsets`).
 */
internal object LocalScanLyricsAndDeltaSupport {

    fun hydrateAudioEntries(
        snapshot: LocalRootScanIndexSnapshot,
    ): Map<String, Pair<AudioReadStamp, LocalAudioFileMetadata>> = buildMap(snapshot.audioEntries.size) {
        for ((uri, record) in snapshot.audioEntries) {
            if (record.parserVersion != LOCAL_SCAN_PARSER_VERSION) continue
            val stamp = LocalFileStamp(record.sizeBytes, record.lastModifiedMs).takeIfKnown() ?: continue
            val parsedMarker = LocalScanFingerprints.parseAudioEncodingMarker(record.encodingMarker) ?: continue
            val meta = LocalScanIndexCodec.decodeAudioMetadata(record.metadataJson) ?: continue
            val (ext, mime, enc) = parsedMarker
            put(uri, AudioReadStamp(stamp, mime, ext, enc) to meta)
        }
    }

    fun hydrateSidecarEntries(
        snapshot: LocalRootScanIndexSnapshot,
    ): Map<String, Pair<LocalLibrarySidecar.DecodeStamp, ParsedLibrarySidecar>> = buildMap(snapshot.sidecarEntries.size) {
        for ((uri, record) in snapshot.sidecarEntries) {
            if (record.parserVersion != LOCAL_SCAN_PARSER_VERSION) continue
            val stamp = LocalFileStamp(record.sizeBytes, record.lastModifiedMs).takeIfKnown() ?: continue
            val kind = LocalScanFingerprints.sidecarKindFromWire(record.kind) ?: continue
            val decoded = LocalScanIndexCodec.decodeSidecarPayload(record.payloadJson) ?: continue
            val (legacyEncoding, parsed) = decoded
            put(uri, LocalLibrarySidecar.DecodeStamp(stamp, kind, legacyEncoding) to parsed)
        }
    }

    fun buildMediaIndexDelta(
        persisted: LocalRootScanIndexSnapshot,
        audioInputs: List<LocalScanCache.Input<AudioReadStamp>>,
        audioValues: List<LocalAudioFileMetadata?>,
        audioParsedIndices: Set<Int>,
        sidecarInputs: List<LocalScanCache.Input<LocalLibrarySidecar.DecodeStamp>>,
        sidecarValues: List<ParsedLibrarySidecar?>,
        sidecarParsedIndices: Set<Int>,
        nowMs: Long,
    ): LocalScanIndexDelta {
        val upsertAudio = mutableListOf<LocalScanAudioCacheRecord>()
        val deleteAudioUris = mutableListOf<String>()
        val activeAudioUris = HashSet<String>(audioInputs.size)

        for ((index, input) in audioInputs.withIndex()) {
            activeAudioUris += input.key
            val stamp = input.stamp
            val value = audioValues[index]
            if (stamp == null || value == null) {
                if (input.key in persisted.audioEntries) deleteAudioUris += input.key
                continue
            }
            val marker = LocalScanFingerprints.audioEncodingMarker(stamp)
            val existing = persisted.audioEntries[input.key]
            val needsUpsert = index in audioParsedIndices ||
                existing == null ||
                existing.parserVersion != LOCAL_SCAN_PARSER_VERSION ||
                existing.sizeBytes != stamp.file.sizeBytes ||
                existing.lastModifiedMs != stamp.file.lastModifiedMs ||
                existing.encodingMarker != marker
            if (needsUpsert) {
                upsertAudio += LocalScanAudioCacheRecord(
                    uriString = input.key,
                    sizeBytes = stamp.file.sizeBytes,
                    lastModifiedMs = stamp.file.lastModifiedMs,
                    encodingMarker = marker,
                    parserVersion = LOCAL_SCAN_PARSER_VERSION,
                    metadataJson = LocalScanIndexCodec.encodeAudioMetadata(value),
                    updatedAtMs = nowMs,
                )
            }
        }
        for (uri in persisted.audioEntries.keys) {
            if (uri !in activeAudioUris) deleteAudioUris += uri
        }

        val upsertSidecars = mutableListOf<LocalScanSidecarCacheRecord>()
        val deleteSidecarUris = mutableListOf<String>()
        val activeSidecarUris = HashSet<String>(sidecarInputs.size)

        for ((index, input) in sidecarInputs.withIndex()) {
            activeSidecarUris += input.key
            val stamp = input.stamp
            val value = sidecarValues[index]
            if (stamp == null || value == null) {
                if (input.key in persisted.sidecarEntries) deleteSidecarUris += input.key
                continue
            }
            val kindWire = LocalScanFingerprints.sidecarKindWire(stamp.kind)
            val existing = persisted.sidecarEntries[input.key]
            val needsUpsert = index in sidecarParsedIndices ||
                existing == null ||
                existing.parserVersion != LOCAL_SCAN_PARSER_VERSION ||
                existing.sizeBytes != stamp.file.sizeBytes ||
                existing.lastModifiedMs != stamp.file.lastModifiedMs ||
                existing.kind != kindWire
            if (needsUpsert) {
                upsertSidecars += LocalScanSidecarCacheRecord(
                    uriString = input.key,
                    sizeBytes = stamp.file.sizeBytes,
                    lastModifiedMs = stamp.file.lastModifiedMs,
                    kind = kindWire,
                    parserVersion = LOCAL_SCAN_PARSER_VERSION,
                    payloadJson = LocalScanIndexCodec.encodeSidecarPayload(stamp.legacyEncoding, value),
                    updatedAtMs = nowMs,
                )
            }
        }
        for (uri in persisted.sidecarEntries.keys) {
            if (uri !in activeSidecarUris) deleteSidecarUris += uri
        }

        return LocalScanIndexDelta(
            upsertAudio = upsertAudio,
            deleteAudioUris = deleteAudioUris,
            upsertSidecars = upsertSidecars,
            deleteSidecarUris = deleteSidecarUris,
        )
    }

    internal data class LyricsIngestionOutcome(
        val upsertLyrics: List<LocalScanLyricsCacheRecord>,
        val deleteLyricsSongIds: List<String>,
        val pruneCachedLyricsSongIds: List<String>,
        val updatedEntries: Map<String, LocalScanLyricsCacheRecord>,
    )

    private data class PendingLyricWork(
        val song: Song,
        val sourceKind: String,
        val stampKey: String?,
        val sidecarUri: String?,
        val embeddedRaw: String?,
        val hadPersistedActive: Boolean,
    )

    private data class ParsedLyricResult(
        val work: PendingLyricWork,
        val record: CachedLyricsRecord?,
    )

    suspend fun ingestLyricsIncremental(
        serverId: ServerId,
        songs: List<Song>,
        sidecarByAudioUri: Map<String, SidecarLyricsEntry>,
        embeddedLyricsBySongId: Map<String, String>,
        previousLyrics: Map<String, LocalScanLyricsCacheRecord>,
        mode: LocalScanMode,
        workers: LocalScanWorkers,
        parserRegistry: LyricsParserRegistry,
        readSidecarLyrics: (String) -> String?,
        lyricsCacheRepository: LyricsCacheRepository,
        nowMs: Long = System.currentTimeMillis(),
    ): LyricsIngestionOutcome {
        val activeSongIds = HashSet<String>(songs.size)
        val pendingWork = ArrayList<PendingLyricWork>()
        val nextEntries = HashMap<String, LocalScanLyricsCacheRecord>(previousLyrics.size)
        val upsertLyrics = mutableListOf<LocalScanLyricsCacheRecord>()
        val deleteLyricsSongIds = mutableListOf<String>()
        val pruneCachedLyricsSongIds = mutableListOf<String>()

        for (song in songs) {
            currentCoroutineContext().ensureActive()
            activeSongIds += song.id
            val previous = previousLyrics[song.id]
            val hadPersistedActive = LocalScanFingerprints.isPersistedLyricsSourceActive(previous)

            // Whole-file lyrics are not on the clipped timeline of a virtual CUE song.
            val sidecar = sidecarByAudioUri[song.path]
            val embeddedRaw = if (sidecar == null) embeddedLyricsBySongId[song.id]?.takeIf { it.isNotBlank() } else null

            if (sidecar == null && embeddedRaw == null) {
                if (hadPersistedActive) {
                    pruneCachedLyricsSongIds += song.id
                }
                if (previous != null) {
                    deleteLyricsSongIds += song.id
                }
                continue
            }

            val sourceKind = if (sidecar != null) {
                LocalScanLyricsCacheRecord.SOURCE_SIDECAR
            } else {
                LocalScanLyricsCacheRecord.SOURCE_EMBEDDED
            }
            val stampKey = if (sidecar != null) {
                LocalScanFingerprints.sidecarLyricsStampKey(sidecar)
            } else {
                LocalScanFingerprints.embeddedLyricsStampKey(embeddedRaw!!)
            }

            if (mode != LocalScanMode.FULL &&
                stampKey != null &&
                previous != null &&
                previous.sourceKind == sourceKind &&
                previous.stampKey == stampKey
            ) {
                nextEntries[song.id] = previous
                continue
            }

            pendingWork += PendingLyricWork(
                song = song,
                sourceKind = sourceKind,
                stampKey = stampKey,
                sidecarUri = sidecar?.uriString,
                embeddedRaw = embeddedRaw,
                hadPersistedActive = hadPersistedActive,
            )
        }

        // Remove & prune lyrics entries for audio files deleted from this root.
        for ((oldSongId, oldRecord) in previousLyrics) {
            if (oldSongId !in activeSongIds) {
                deleteLyricsSongIds += oldSongId
                if (LocalScanFingerprints.isPersistedLyricsSourceActive(oldRecord)) {
                    pruneCachedLyricsSongIds += oldSongId
                }
            }
        }

        if (pendingWork.isNotEmpty()) {
            val parsedResults = arrayOfNulls<ParsedLyricResult>(pendingWork.size)
            workers.forEachIndex(pendingWork.size) { index ->
                val work = pendingWork[index]
                val rawText = if (work.sidecarUri != null) {
                    readSidecarLyrics(work.sidecarUri)
                } else {
                    work.embeddedRaw
                }
                val parsed = rawText?.let { text ->
                    parserRegistry.parse(
                        rawText = text,
                        context = LyricsParseContext(
                            songId = work.song.id,
                            serverId = serverId,
                            source = LyricsSource.EMBEDDED_TAG,
                            displayTitle = work.song.title,
                            displayArtist = work.song.displayArtist,
                        ),
                    )?.takeUnless { it.isEmpty }
                }
                val cachedRecord = parsed?.let { track ->
                    CachedLyricsRecord(
                        serverId = serverId,
                        songId = work.song.id,
                        source = LyricsSource.EMBEDDED_TAG,
                        language = track.language,
                        displayTitle = track.displayTitle ?: work.song.title,
                        displayArtist = track.displayArtist ?: work.song.displayArtist,
                        offsetMs = track.offsetMs,
                        userOffsetMs = 0L,
                        isSynced = track.isSynced,
                        payloadJson = LyricsTrackSerializer.encode(track),
                        cachedAtEpochMs = nowMs,
                    )
                }
                parsedResults[index] = ParsedLyricResult(work, cachedRecord)
            }

            for (result in parsedResults) {
                currentCoroutineContext().ensureActive()
                val item = result ?: continue
                val work = item.work
                val cached = item.record
                if (cached != null) {
                    val existingOffset = lyricsCacheRepository.getCachedLyrics(serverId, work.song.id)?.userOffsetMs ?: 0L
                    lyricsCacheRepository.saveCachedLyrics(cached.copy(userOffsetMs = existingOffset))
                    if (work.stampKey != null) {
                        val indexRecord = LocalScanLyricsCacheRecord(
                            songId = work.song.id,
                            sourceKind = work.sourceKind,
                            stampKey = work.stampKey,
                            sidecarUri = work.sidecarUri,
                            updatedAtMs = nowMs,
                        )
                        upsertLyrics += indexRecord
                        nextEntries[work.song.id] = indexRecord
                    } else if (work.song.id in previousLyrics) {
                        deleteLyricsSongIds += work.song.id
                    }
                } else {
                    if (work.hadPersistedActive) {
                        pruneCachedLyricsSongIds += work.song.id
                    }
                    if (work.song.id in previousLyrics) {
                        deleteLyricsSongIds += work.song.id
                    }
                }
            }
        }

        return LyricsIngestionOutcome(
            upsertLyrics = upsertLyrics,
            deleteLyricsSongIds = deleteLyricsSongIds.distinct(),
            pruneCachedLyricsSongIds = pruneCachedLyricsSongIds.distinct(),
            updatedEntries = nextEntries,
        )
    }
}
