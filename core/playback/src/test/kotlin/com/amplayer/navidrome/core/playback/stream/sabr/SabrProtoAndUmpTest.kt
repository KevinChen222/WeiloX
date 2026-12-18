package com.amplayer.navidrome.core.playback.stream.sabr

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SabrProtoAndUmpTest {

    @Test
    fun umpVarIntBoundaryRoundTripsAndExactWireEncoding() {
        val boundaryValues = listOf(
            0L to byteArrayOf(0x00),
            1L to byteArrayOf(0x01),
            127L to byteArrayOf(0x7F),
            128L to byteArrayOf(0x80.toByte(), 0x02),
            16_383L to byteArrayOf(0xBF.toByte(), 0xFF.toByte()),
            16_384L to byteArrayOf(0xC0.toByte(), 0x00, 0x02),
            2_097_151L to byteArrayOf(0xDF.toByte(), 0xFF.toByte(), 0xFF.toByte()),
            2_097_152L to byteArrayOf(0xE0.toByte(), 0x00, 0x00, 0x02),
            268_435_455L to byteArrayOf(0xEF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()),
            268_435_456L to byteArrayOf(0xF0.toByte(), 0x00, 0x00, 0x00, 0x10),
            0x8000_0000L to byteArrayOf(0xF0.toByte(), 0x00, 0x00, 0x00, 0x80.toByte()),
            0xFFFF_FFFFL to byteArrayOf(0xF0.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()),
        )

        for ((value, expectedBytes) in boundaryValues) {
            val encoded = UmpVarInt.encode(value)
            assertArrayEquals("Encoding mismatch for $value", expectedBytes, encoded)
            val expectedLen = UmpVarInt.encodedLengthForFirstByte(encoded[0].toInt() and 0xFF)
            assertEquals("Length mismatch for $value", expectedBytes.size, expectedLen)
            val decoded = UmpVarInt.decode(encoded, 0, expectedLen)
            assertEquals("Decoding mismatch for $value", value, decoded)
        }
    }

    @Test
    fun umpStreamParserHandlesOneByteChunksInterleavedMediaUnsignedHeaderIdsAndSkipsUnknownParts() {
        val header0 = SabrTestMediaFixtures.encodeMediaHeader(
            headerId = 0,
            videoId = "vid1",
            itag = 251,
            isInitSegment = false,
            segmentNum = 1,
            segmentLengthBytes = 6,
        )
        val header200 = SabrTestMediaFixtures.encodeMediaHeader(
            headerId = 200,
            videoId = "vid1",
            itag = 140,
            isInitSegment = false,
            segmentNum = 1,
            segmentLengthBytes = 4,
        )

        val wireStream = SabrTestMediaFixtures.concat(
            SabrTestMediaFixtures.umpPart(UmpPartId.MEDIA_HEADER, header0),
            SabrTestMediaFixtures.umpPart(UmpPartId.MEDIA_HEADER, header200),
            SabrTestMediaFixtures.umpPart(999, ByteArray(200) { 0x5A }), // unknown skippable part (2-byte varint!)
            SabrTestMediaFixtures.umpMediaPart(0, byteArrayOf(1, 2, 3)),
            SabrTestMediaFixtures.umpMediaPart(200, byteArrayOf(10, 20)),
            SabrTestMediaFixtures.umpMediaPart(0, byteArrayOf(4, 5, 6)),
            SabrTestMediaFixtures.umpMediaPart(200, byteArrayOf(30, 40)),
            SabrTestMediaFixtures.umpMediaEndPart(0),
            SabrTestMediaFixtures.umpMediaEndPart(200),
            SabrTestMediaFixtures.umpPart(UmpPartId.END_OF_TRACK, ByteArray(0)),
        )

        val partsSeen = mutableListOf<Pair<Int, ByteArray>>()
        val mediaByHeader = HashMap<Int, MutableList<Byte>>()

        val parser = UmpStreamParser(
            listener = object : UmpPartListener {
                override fun shouldBufferPart(partType: Int): Boolean =
                    partType == UmpPartId.MEDIA_HEADER ||
                        partType == UmpPartId.MEDIA_END ||
                        partType == UmpPartId.END_OF_TRACK

                override fun onPart(partType: Int, payload: ByteArray) {
                    partsSeen.add(partType to payload)
                }

                override fun onMediaData(headerId: Int, buffer: ByteArray, offset: Int, length: Int) {
                    val list = mediaByHeader.getOrPut(headerId) { ArrayList() }
                    for (i in offset until offset + length) list.add(buffer[i])
                }
            },
        )

        // Feed strictly 1 byte at a time to exercise every incremental state boundary.
        for (i in wireStream.indices) {
            parser.feed(wireStream, i, 1)
        }
        parser.finish()

        assertEquals(5, partsSeen.size)
        assertEquals(UmpPartId.MEDIA_HEADER, partsSeen[0].first)
        assertEquals(UmpPartId.MEDIA_HEADER, partsSeen[1].first)
        assertEquals(UmpPartId.MEDIA_END, partsSeen[2].first)
        assertEquals(0, partsSeen[2].second[0].toInt() and 0xFF)
        assertEquals(UmpPartId.MEDIA_END, partsSeen[3].first)
        assertEquals(200, partsSeen[3].second[0].toInt() and 0xFF)
        assertEquals(UmpPartId.END_OF_TRACK, partsSeen[4].first)

        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), mediaByHeader[0]!!.toByteArray())
        assertArrayEquals(byteArrayOf(10, 20, 30, 40), mediaByHeader[200]!!.toByteArray())
    }

    @Test
    fun umpStreamParserRejectsEmptyMediaPartSizeCapAndTruncatedEof() {
        val noopListener = object : UmpPartListener {
            override fun shouldBufferPart(partType: Int): Boolean = true
            override fun onPart(partType: Int, payload: ByteArray) = Unit
            override fun onMediaData(headerId: Int, buffer: ByteArray, offset: Int, length: Int) = Unit
        }

        // Empty MEDIA (size 0) missing leading headerId byte
        try {
            UmpStreamParser(noopListener).feed(SabrTestMediaFixtures.umpPart(UmpPartId.MEDIA, ByteArray(0)))
            fail("Expected empty MEDIA part to throw UmpParseException")
        } catch (_: UmpParseException) {
            // Expected
        }

        // Size cap violation before allocating
        try {
            val capped = UmpStreamParser(noopListener, maxControlPartBytes = 16, maxResponseBytes = 64)
            capped.feed(SabrTestMediaFixtures.concat(UmpVarInt.encode(UmpPartId.SABR_ERROR.toLong()), UmpVarInt.encode(32)))
            fail("Expected control part exceeding cap to throw UmpParseException")
        } catch (_: UmpParseException) {
            // Expected
        }

        // Truncated payload at EOF
        try {
            val p = UmpStreamParser(noopListener)
            val full = SabrTestMediaFixtures.umpPart(UmpPartId.SABR_ERROR, byteArrayOf(1, 2, 3, 4))
            p.feed(full, 0, full.size - 1)
            p.finish()
            fail("Expected truncated EOF to throw UmpParseException")
        } catch (_: UmpParseException) {
            // Expected
        }
    }

    @Test
    fun protobufGoldenWireVectorsMatchGooglevideoSchema() {
        // 1. FormatId absent lastModified vs explicit zero lastModified ("0")
        val absentLmt = SabrProtoWire.encodeMessage {
            SabrFormatId(itag = 251, lastModified = null, xtags = "").encodeTo(this)
        }
        val zeroLmt = SabrProtoWire.encodeMessage {
            SabrFormatId(itag = 251, lastModified = 0L, xtags = "").encodeTo(this)
        }
        assertNull(SabrFormatId.decode(SabrProtoReader(absentLmt)).lastModified)
        assertEquals(0L, SabrFormatId.decode(SabrProtoReader(zeroLmt)).lastModified)
        assertTrue(zeroLmt.size > absentLmt.size)

        // 2. BufferedRange always emits field 2 start_time_ms even when 0
        val bufferedBytes = SabrProtoWire.encodeMessage {
            SabrBufferedRange(
                formatId = SabrFormatId(itag = 140, lastModified = 123456L),
                startTimeMs = 0L,
                durationMs = 5000L,
                startSegmentIndex = 1,
                endSegmentIndex = 2,
            ).encodeTo(this)
        }
        val brReader = SabrProtoReader(bufferedBytes)
        val brTags = mutableListOf<Int>()
        while (brReader.hasNext()) {
            val tag = brReader.readTag()
            brTags.add(tag)
            brReader.skipField(SabrProtoWire.tagWireType(tag))
        }
        // Tags: 1->10, 2->16, 3->24, 4->32, 5->40, 6->50
        assertEquals(listOf(10, 16, 24, 32, 40, 50), brTags)

        // 3. StreamerContext.SabrContext encodes value at field 2 (tag 18) vs SabrContextUpdate field 3 (tag 26)
        val ctxValue = byteArrayOf(0x0A, 0x0B, 0x0C)
        val reqContextBytes = SabrProtoWire.encodeMessage {
            SabrContextProto(type = 7, value = ctxValue).encodeTo(this)
        }
        // Expected: tag 8 (field 1 varint), val 7, tag 18 (field 2 bytes), len 3, 0x0A 0x0B 0x0C
        assertArrayEquals(byteArrayOf(8, 7, 18, 3, 0x0A, 0x0B, 0x0C), reqContextBytes)

        val updateBytes = SabrTestMediaFixtures.encodeSabrContextUpdate(
            type = 7,
            value = ctxValue,
            sendByDefault = true,
            writePolicy = SabrContextWritePolicy.KEEP_EXISTING,
            scope = 1,
        )
        val decodedUpdate = SabrContextUpdateProto.decode(updateBytes)
        assertEquals(7, decodedUpdate.type)
        assertArrayEquals(ctxValue, decodedUpdate.value)
        assertTrue(decodedUpdate.sendByDefault)
        assertEquals(SabrContextWritePolicy.KEEP_EXISTING, decodedUpdate.writePolicy)

        // 4. SabrContextSendingPolicy decodes BOTH unpacked (wire 0) and packed (wire 2) repeated int32
        val packedSendingPolicy = SabrProtoWire.encodeMessage {
            writeBytes(1, byteArrayOf(1, 5)) // packed start_policy = [1, 5]
            writeInt32(2, 9) // unpacked stop_policy = [9]
            writeBytes(3, byteArrayOf(2, 4)) // packed discard_policy = [2, 4]
        }
        val decodedPolicy = SabrContextSendingPolicyProto.decode(packedSendingPolicy)
        assertEquals(listOf(1, 5), decodedPolicy.startPolicy)
        assertEquals(listOf(9), decodedPolicy.stopPolicy)
        assertEquals(listOf(2, 4), decodedPolicy.discardPolicy)

        // 5. MediaHeader TimeRange fallback + FormatInitializationMetadata end_time_ticks fallback
        val headerWithTimeRange = SabrTestMediaFixtures.encodeMediaHeader(
            headerId = 3,
            videoId = "v1",
            itag = 251,
            isInitSegment = false,
            segmentNum = 2,
            startMs = 0L,
            durationMs = 0L,
            timeRange = SabrTimeRange(startTicks = 480_000L, durationTicks = 240_000L, timescale = 48_000),
        )
        val decodedHeader = SabrMediaHeader.decode(headerWithTimeRange)
        assertEquals(10_000L, decodedHeader.effectiveStartMs())
        assertEquals(5_000L, decodedHeader.effectiveDurationMs())

        val initMetaTicks = SabrTestMediaFixtures.encodeFormatInitMetadata(
            videoId = "v1",
            itag = 251,
            endSegmentNum = 12,
            endTimeTicks = 2_880_000L,
            endTimeTimescale = 48_000L,
        )
        val decodedInitMeta = SabrFormatInitMetadata.decode(initMetaTicks)
        assertEquals(60_000L, decodedInitMeta.effectiveDurationMs())
        assertEquals(12L, decodedInitMeta.endSegmentNum)

        // 6. VideoPlaybackAbrRequest top-level tags + ZigZag sint32 + float32 playback_rate
        val abrReq = VideoPlaybackAbrRequestProto(
            clientAbrState = SabrClientAbrState(
                playerTimeMs = 15_000L,
                playbackRate = 1.5f,
                lastManualDirection = -1,
                enabledTrackTypesBitfield = SabrEnabledTrackTypes.AUDIO_ONLY,
            ),
            initializationFormatIds = listOf(SabrFormatId(itag = 251)),
            bufferedRanges = listOf(
                SabrBufferedRange(SabrFormatId(itag = 251), 0L, 5000L, 1, 1),
            ),
            videoPlaybackUstreamerConfig = byteArrayOf(1, 2, 3),
            selectedAudioFormatIds = listOf(SabrFormatId(itag = 251)),
            streamerContext = SabrStreamerContextProto(
                clientInfo = SabrClientInfoProto(clientName = 3, clientVersion = "20.0", hl = "en"),
                poToken = byteArrayOf(9, 8),
                playbackCookie = byteArrayOf(7, 6),
                sabrContexts = listOf(SabrContextProto(1, byteArrayOf(5))),
                unsentSabrContexts = listOf(2, 3),
            ),
        )
        val encodedAbr = abrReq.encode()
        val topFields = mutableListOf<Int>()
        val topReader = SabrProtoReader(encodedAbr)
        while (topReader.hasNext()) {
            val tag = topReader.readTag()
            topFields.add(SabrProtoWire.tagFieldNumber(tag))
            topReader.skipField(SabrProtoWire.tagWireType(tag))
        }
        assertEquals(listOf(1, 2, 3, 5, 16, 19), topFields)

        // Verify ZigZag + float round-trip
        val zigZagBytes = SabrProtoWire.encodeMessage {
            writeSInt32(14, -2)
            writeFloat(35, 1.25f)
        }
        val zr = SabrProtoReader(zigZagBytes)
        assertEquals(SabrProtoWire.makeTag(14, SabrProtoWire.WIRE_TYPE_VARINT), zr.readTag())
        assertEquals(-2, zr.readSInt32())
        assertEquals(SabrProtoWire.makeTag(35, SabrProtoWire.WIRE_TYPE_FIXED32), zr.readTag())
        assertEquals(1.25f, zr.readFloat(), 0.0001f)
        assertFalse(zr.hasNext())
    }
}
