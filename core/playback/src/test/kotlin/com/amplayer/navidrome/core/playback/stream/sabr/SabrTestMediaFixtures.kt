package com.amplayer.navidrome.core.playback.stream.sabr

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin generators for standards-compliant fMP4/AAC-LC and WebM/Opus init + media segments
 * and UMP response streams, used by JVM protocol and Media3 extractor tests.
 */
internal object SabrTestMediaFixtures {

    // --- UMP framing helpers ---

    fun umpPart(partType: Int, payload: ByteArray): ByteArray {
        val typeBytes = UmpVarInt.encode(partType.toLong())
        val sizeBytes = UmpVarInt.encode(payload.size.toLong())
        val out = ByteArray(typeBytes.size + sizeBytes.size + payload.size)
        System.arraycopy(typeBytes, 0, out, 0, typeBytes.size)
        System.arraycopy(sizeBytes, 0, out, typeBytes.size, sizeBytes.size)
        System.arraycopy(payload, 0, out, typeBytes.size + sizeBytes.size, payload.size)
        return out
    }

    fun umpMediaPart(headerId: Int, data: ByteArray): ByteArray {
        val payload = ByteArray(1 + data.size)
        payload[0] = (headerId and 0xFF).toByte()
        System.arraycopy(data, 0, payload, 1, data.size)
        return umpPart(UmpPartId.MEDIA, payload)
    }

    fun umpMediaEndPart(headerId: Int): ByteArray =
        umpPart(UmpPartId.MEDIA_END, byteArrayOf((headerId and 0xFF).toByte()))

    fun concat(vararg chunks: ByteArray): ByteArray {
        val total = chunks.sumOf { it.size }
        val out = ByteArray(total)
        var pos = 0
        for (chunk in chunks) {
            System.arraycopy(chunk, 0, out, pos, chunk.size)
            pos += chunk.size
        }
        return out
    }

    // --- Protobuf server-message builders for MockWebServer responses ---

    fun encodeFormatInitMetadata(
        videoId: String,
        itag: Int,
        lastModified: Long? = null,
        xtags: String = "",
        endTimeMs: Long = 0L,
        endSegmentNum: Long = 0L,
        mimeType: String = "audio/mp4; codecs=\"mp4a.40.2\"",
        endTimeTicks: Long = 0L,
        endTimeTimescale: Long = 0L,
    ): ByteArray = SabrProtoWire.encodeMessage {
        writeString(1, videoId)
        writeMessage(2) {
            SabrFormatId(itag = itag, lastModified = lastModified, xtags = xtags).encodeTo(this)
        }
        if (endTimeMs > 0L) writeInt64(3, endTimeMs)
        if (endSegmentNum > 0L) writeInt64(4, endSegmentNum)
        if (mimeType.isNotEmpty()) writeString(5, mimeType)
        if (endTimeTicks > 0L) writeInt64(9, endTimeTicks)
        if (endTimeTimescale > 0L) writeInt64(10, endTimeTimescale)
    }

    fun encodeMediaHeader(
        headerId: Int,
        videoId: String,
        itag: Int,
        isInitSegment: Boolean,
        segmentNum: Int = 0,
        startMs: Long = 0L,
        durationMs: Long = 0L,
        segmentLengthBytes: Long = 0L,
        lastModified: Long? = null,
        xtags: String = "",
        compressionType: Int = SabrCompressionType.UNKNOWN,
        timeRange: SabrTimeRange? = null,
    ): ByteArray = SabrProtoWire.encodeMessage {
        writeUInt32(1, headerId)
        writeString(2, videoId)
        writeInt32(3, itag)
        lastModified?.let { writeUInt64(4, it) }
        if (xtags.isNotEmpty()) writeString(5, xtags)
        if (compressionType != SabrCompressionType.UNKNOWN) writeInt32(7, compressionType)
        writeBool(8, isInitSegment)
        if (segmentNum > 0) writeInt32(9, segmentNum)
        if (startMs > 0L) writeInt64(11, startMs)
        if (durationMs > 0L) writeInt64(12, durationMs)
        writeMessage(13) {
            SabrFormatId(itag = itag, lastModified = lastModified, xtags = xtags).encodeTo(this)
        }
        if (segmentLengthBytes > 0L) writeInt64(14, segmentLengthBytes)
        if (timeRange != null) {
            writeMessage(15) { timeRange.encodeTo(this) }
        }
    }

    fun encodeNextRequestPolicy(
        targetAudioReadaheadMs: Int = 0,
        backoffTimeMs: Int = 0,
        minAudioReadaheadMs: Int = 0,
        playbackCookie: ByteArray? = null,
    ): ByteArray = SabrProtoWire.encodeMessage {
        if (targetAudioReadaheadMs > 0) writeInt32(1, targetAudioReadaheadMs)
        if (backoffTimeMs > 0) writeInt32(4, backoffTimeMs)
        if (minAudioReadaheadMs > 0) writeInt32(5, minAudioReadaheadMs)
        if (playbackCookie != null) writeBytes(7, playbackCookie)
    }

    fun encodeSabrRedirect(url: String): ByteArray = SabrProtoWire.encodeMessage {
        writeString(1, url)
    }

    fun encodeSabrError(type: String, code: Int): ByteArray = SabrProtoWire.encodeMessage {
        writeString(1, type)
        writeInt32(2, code)
    }

    fun encodeReloadPlaybackContext(token: String): ByteArray = SabrProtoWire.encodeMessage {
        writeMessage(1) {
            writeString(1, token)
        }
    }

    fun encodeSabrContextUpdate(
        type: Int,
        value: ByteArray,
        sendByDefault: Boolean = true,
        writePolicy: Int = SabrContextWritePolicy.OVERWRITE,
        scope: Int = 1,
    ): ByteArray = SabrProtoWire.encodeMessage {
        writeInt32(1, type)
        writeInt32(2, scope)
        writeBytes(3, value)
        writeBool(4, sendByDefault)
        writeInt32(5, writePolicy)
    }

    fun encodeSabrContextSendingPolicy(
        startPolicy: List<Int> = emptyList(),
        stopPolicy: List<Int> = emptyList(),
        discardPolicy: List<Int> = emptyList(),
    ): ByteArray = SabrProtoWire.encodeMessage {
        for (v in startPolicy) writeInt32(1, v)
        for (v in stopPolicy) writeInt32(2, v)
        for (v in discardPolicy) writeInt32(3, v)
    }

    fun encodeStreamProtectionStatus(status: Int, maxRetries: Int = 0): ByteArray = SabrProtoWire.encodeMessage {
        writeInt32(1, status)
        if (maxRetries > 0) writeInt32(2, maxRetries)
    }

    // --- fMP4 / AAC-LC container generator (48 kHz or 44.1 kHz stereo) ---

    fun buildFmp4AacInitSegment(sampleRateHz: Int = 48_000, channels: Int = 2): ByteArray {
        val ftyp = mp4Box("ftyp", ByteBuffer.allocate(20).apply {
            put("isom".toByteArray(StandardCharsets.US_ASCII))
            putInt(512)
            put("isom".toByteArray(StandardCharsets.US_ASCII))
            put("iso5".toByteArray(StandardCharsets.US_ASCII))
            put("mp41".toByteArray(StandardCharsets.US_ASCII))
        }.array())

        val mvhd = mp4FullBox("mvhd", 0, 0, ByteBuffer.allocate(96).apply {
            putInt(0) // creation_time
            putInt(0) // modification_time
            putInt(sampleRateHz) // timescale
            putInt(0) // duration
            putInt(0x00010000) // rate 1.0
            putShort(0x0100) // volume 1.0
            putShort(0) // reserved
            putInt(0); putInt(0) // reserved
            // Unity matrix
            putInt(0x00010000); putInt(0); putInt(0)
            putInt(0); putInt(0x00010000); putInt(0)
            putInt(0); putInt(0); putInt(0x40000000)
            repeat(6) { putInt(0) } // pre_defined
            putInt(2) // next_track_ID
        }.array())

        val tkhd = mp4FullBox("tkhd", 0, 3, ByteBuffer.allocate(80).apply {
            putInt(0); putInt(0) // creation/mod
            putInt(1) // track_ID
            putInt(0) // reserved
            putInt(0) // duration
            putInt(0); putInt(0) // reserved
            putShort(0); putShort(0) // layer, alternate_group
            putShort(0x0100) // volume
            putShort(0) // reserved
            putInt(0x00010000); putInt(0); putInt(0)
            putInt(0); putInt(0x00010000); putInt(0)
            putInt(0); putInt(0); putInt(0x40000000)
            putInt(0); putInt(0) // width, height
        }.array())

        val mdhd = mp4FullBox("mdhd", 0, 0, ByteBuffer.allocate(20).apply {
            putInt(0); putInt(0)
            putInt(sampleRateHz)
            putInt(0)
            putShort(0x55C4) // "und"
            putShort(0)
        }.array())

        val hdlr = mp4FullBox("hdlr", 0, 0, ByteBuffer.allocate(33).apply {
            putInt(0)
            put("soun".toByteArray(StandardCharsets.US_ASCII))
            putInt(0); putInt(0); putInt(0)
            put("SoundHandler\u0000".toByteArray(StandardCharsets.US_ASCII))
        }.array())

        val smhd = mp4FullBox("smhd", 0, 0, ByteArray(4))
        val urlBox = mp4FullBox("url ", 0, 1, ByteArray(0))
        val dref = mp4FullBox("dref", 0, 0, concat(int32Be(1), urlBox))
        val dinf = mp4Box("dinf", dref)

        val asc = buildAacAudioSpecificConfig(sampleRateHz, channels)
        val esds = mp4FullBox("esds", 0, 0, buildEsdsPayload(asc))
        val mp4aHeader = ByteBuffer.allocate(28).apply {
            put(ByteArray(6)) // reserved
            putShort(1) // data_reference_index
            putInt(0); putInt(0) // reserved
            putShort(channels.toShort())
            putShort(16) // sample_size
            putShort(0); putShort(0) // pre_defined, reserved
            putInt(sampleRateHz shl 16) // 16.16 fixed point
        }.array()
        val mp4a = mp4Box("mp4a", concat(mp4aHeader, esds))
        val stsd = mp4FullBox("stsd", 0, 0, concat(int32Be(1), mp4a))
        val stts = mp4FullBox("stts", 0, 0, int32Be(0))
        val stsc = mp4FullBox("stsc", 0, 0, int32Be(0))
        val stsz = mp4FullBox("stsz", 0, 0, concat(int32Be(0), int32Be(0)))
        val stco = mp4FullBox("stco", 0, 0, int32Be(0))
        val stbl = mp4Box("stbl", concat(stsd, stts, stsc, stsz, stco))
        val minf = mp4Box("minf", concat(smhd, dinf, stbl))
        val mdia = mp4Box("mdia", concat(mdhd, hdlr, minf))
        val trak = mp4Box("trak", concat(tkhd, mdia))

        val trex = mp4FullBox("trex", 0, 0, ByteBuffer.allocate(20).apply {
            putInt(1) // track_ID
            putInt(1) // default_sample_description_index
            putInt(1024) // default_sample_duration
            putInt(0) // default_sample_size
            putInt(0x02000000) // default_sample_flags (sync sample)
        }.array())
        val mvex = mp4Box("mvex", trex)
        val moov = mp4Box("moov", concat(mvhd, trak, mvex))
        return concat(ftyp, moov)
    }

    fun buildFmp4AacMediaSegment(
        sequenceNumber: Int,
        baseDecodeTimeTicks: Long,
        sampleCount: Int = 4,
        sampleDurationTicks: Int = 1024,
        samplePayloadSize: Int = 16,
    ): ByteArray {
        val mfhd = mp4FullBox("mfhd", 0, 0, int32Be(sequenceNumber))
        // tfhd flags: 0x020000 (default-base-is-moof) | 0x08 (default-sample-duration) | 0x10 (default-sample-size)
        val tfhd = mp4FullBox("tfhd", 0, 0x020018, ByteBuffer.allocate(12).apply {
            putInt(1) // track_ID
            putInt(sampleDurationTicks)
            putInt(samplePayloadSize)
        }.array())
        val tfdt = mp4FullBox("tfdt", 1, 0, ByteBuffer.allocate(8).putLong(baseDecodeTimeTicks).array())
        // First build with placeholder data_offset = 0 to compute exact moof size.
        val trunPlaceholder = mp4FullBox("trun", 0, 0x000001, concat(int32Be(sampleCount), int32Be(0)))
        val trafPlaceholder = mp4Box("traf", concat(tfhd, tfdt, trunPlaceholder))
        val moofSize = mp4Box("moof", concat(mfhd, trafPlaceholder)).size

        val dataOffset = moofSize + 8 // start of mdat payload relative to moof start
        val trun = mp4FullBox("trun", 0, 0x000001, concat(int32Be(sampleCount), int32Be(dataOffset)))
        val traf = mp4Box("traf", concat(tfhd, tfdt, trun))
        val moof = mp4Box("moof", concat(mfhd, traf))

        val payload = ByteArray(sampleCount * samplePayloadSize) { ((it + sequenceNumber) and 0x7F).toByte() }
        val mdat = mp4Box("mdat", payload)
        return concat(moof, mdat)
    }

    // --- WebM / Opus container generator (48 kHz stereo) ---

    fun buildWebmOpusInitSegment(channels: Int = 2): ByteArray {
        val ebmlBody = concat(
            ebmlElement(0x4286, byteArrayOf(1)), // EBMLVersion
            ebmlElement(0x42F7, byteArrayOf(1)), // EBMLReadVersion
            ebmlElement(0x42F2, byteArrayOf(4)), // EBMLMaxIDLength
            ebmlElement(0x42F3, byteArrayOf(8)), // EBMLMaxSizeLength
            ebmlElement(0x4282, "webm".toByteArray(StandardCharsets.US_ASCII)), // DocType
            ebmlElement(0x4287, byteArrayOf(4)), // DocTypeVersion
            ebmlElement(0x4285, byteArrayOf(2)), // DocTypeReadVersion
        )
        val ebml = ebmlElement(0x1A45DFA3, ebmlBody)

        // Info: TimecodeScale = 1,000,000 ns (1 ms)
        val infoBody = ebmlElement(0x2AD7B1, byteArrayOf(0x0F, 0x42, 0x40))
        val info = ebmlElement(0x1549A966, infoBody)

        // OpusHead (19 bytes)
        val opusHead = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("OpusHead".toByteArray(StandardCharsets.US_ASCII))
            put(1.toByte()) // version
            put(channels.toByte()) // channel count
            putShort(312.toShort()) // pre-skip
            putInt(48_000) // input sample rate
            putShort(0) // output gain
            put(0.toByte()) // mapping family
        }.array()

        val freqBytes = ByteBuffer.allocate(4).putFloat(48_000.0f).array()
        val audioElement = ebmlElement(
            0xE1,
            concat(
                ebmlElement(0xB5, freqBytes), // SamplingFrequency
                ebmlElement(0x9F, byteArrayOf(channels.toByte())), // Channels
            ),
        )
        val trackEntry = ebmlElement(
            0xAE,
            concat(
                ebmlElement(0xD7, byteArrayOf(1)), // TrackNumber = 1
                ebmlElement(0x73C5, byteArrayOf(1)), // TrackUID = 1
                ebmlElement(0x83, byteArrayOf(2)), // TrackType = audio
                ebmlElement(0x86, "A_OPUS".toByteArray(StandardCharsets.US_ASCII)), // CodecID
                ebmlElement(0x56AA, byteArrayOf(0x63, 0x2E, 0xA0.toByte())), // CodecDelay = 6,500,000 ns
                ebmlElement(0x56BB, byteArrayOf(0x04, 0xC4.toByte(), 0xB4.toByte(), 0x00)), // SeekPreRoll = 80,000,000 ns
                ebmlElement(0x63A2, opusHead), // CodecPrivate
                audioElement,
            ),
        )
        val tracks = ebmlElement(0x1654AE6B, trackEntry)

        // Segment header with unknown size (0x01FFFFFFFFFFFFFF) followed by Info + Tracks.
        val segmentHeader = byteArrayOf(
            0x18, 0x53, 0x80.toByte(), 0x67,
            0x01, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
        )
        return concat(ebml, segmentHeader, info, tracks)
    }

    fun buildWebmOpusMediaCluster(
        clusterTimestampMs: Long,
        packetCount: Int = 4,
        packetDurationMs: Int = 20,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ebmlElement(0xE7, ebmlUnsignedIntBytes(clusterTimestampMs)))
        for (i in 0 until packetCount) {
            val relTime = i * packetDurationMs
            val block = byteArrayOf(
                0x81.toByte(), // TrackNumber VINT = 1
                ((relTime ushr 8) and 0xFF).toByte(),
                (relTime and 0xFF).toByte(),
                0x80.toByte(), // flags: keyframe
                0xFC.toByte(), 0xFF.toByte(), 0xFE.toByte(), // minimal Opus frame bytes
            )
            out.write(ebmlElement(0xA3, block)) // SimpleBlock
        }
        return ebmlElement(0x1F43B675, out.toByteArray())
    }

    // --- Private binary helpers ---

    private fun buildAacAudioSpecificConfig(sampleRateHz: Int, channels: Int): ByteArray {
        val freqIndex = when (sampleRateHz) {
            96_000 -> 0
            88_200 -> 1
            64_000 -> 2
            48_000 -> 3
            44_100 -> 4
            32_000 -> 5
            24_000 -> 6
            else -> 3
        }
        // AAC-LC (objectType = 2): 5 bits objectType | 4 bits freqIndex | 4 bits channels | 3 bits 0
        val bits = (2 shl 11) or (freqIndex shl 7) or (channels shl 3)
        return byteArrayOf(((bits ushr 8) and 0xFF).toByte(), (bits and 0xFF).toByte())
    }

    private fun buildEsdsPayload(audioSpecificConfig: ByteArray): ByteArray {
        val decSpec = byteArrayOf(0x05, audioSpecificConfig.size.toByte()) + audioSpecificConfig
        val decCfgBody = byteArrayOf(
            0x40, // Audio ISO/IEC 14496-3 (AAC)
            0x15, // streamType=audio (5 << 2 | 1)
            0x00, 0x00, 0x00, // bufferSizeDB
            0x00, 0x01, 0xF4.toByte(), 0x00, // maxBitrate = 128000
            0x00, 0x01, 0xF4.toByte(), 0x00, // avgBitrate = 128000
        ) + decSpec
        val decCfg = byteArrayOf(0x04, decCfgBody.size.toByte()) + decCfgBody
        val slCfg = byteArrayOf(0x06, 0x01, 0x02)
        val esBody = byteArrayOf(0x00, 0x01, 0x00) + decCfg + slCfg
        return byteArrayOf(0x03, esBody.size.toByte()) + esBody
    }

    private fun mp4Box(type: String, payload: ByteArray): ByteArray {
        val size = 8 + payload.size
        return ByteBuffer.allocate(size).apply {
            putInt(size)
            put(type.toByteArray(StandardCharsets.US_ASCII))
            put(payload)
        }.array()
    }

    private fun mp4FullBox(type: String, version: Int, flags: Int, payload: ByteArray): ByteArray {
        val vf = ((version and 0xFF) shl 24) or (flags and 0x00FFFFFF)
        return mp4Box(type, concat(int32Be(vf), payload))
    }

    private fun int32Be(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()

    private fun ebmlElement(id: Int, payload: ByteArray): ByteArray {
        val idBytes = ebmlIdBytes(id)
        val sizeBytes = ebmlVintSize(payload.size.toLong())
        return concat(idBytes, sizeBytes, payload)
    }

    private fun ebmlIdBytes(id: Int): ByteArray = when {
        id <= 0xFF -> byteArrayOf(id.toByte())
        id <= 0xFFFF -> byteArrayOf((id ushr 8).toByte(), id.toByte())
        id <= 0xFFFFFF -> byteArrayOf((id ushr 16).toByte(), (id ushr 8).toByte(), id.toByte())
        else -> byteArrayOf((id ushr 24).toByte(), (id ushr 16).toByte(), (id ushr 8).toByte(), id.toByte())
    }

    private fun ebmlVintSize(size: Long): ByteArray = when {
        size < 0x7FL -> byteArrayOf((size or 0x80L).toByte())
        size < 0x3FFFL -> byteArrayOf(((size ushr 8) or 0x40L).toByte(), (size and 0xFFL).toByte())
        else -> byteArrayOf(
            ((size ushr 24) or 0x10L).toByte(),
            ((size ushr 16) and 0xFFL).toByte(),
            ((size ushr 8) and 0xFFL).toByte(),
            (size and 0xFFL).toByte(),
        )
    }

    private fun ebmlUnsignedIntBytes(value: Long): ByteArray {
        if (value == 0L) return byteArrayOf(0)
        val bytes = ArrayList<Byte>(8)
        var v = value
        while (v > 0L) {
            bytes.add((v and 0xFFL).toByte())
            v = v ushr 8
        }
        bytes.reverse()
        return bytes.toByteArray()
    }
}
