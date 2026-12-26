package com.amplayer.navidrome.core.mediacontainer

/**
 * Reusable parsed frame-header state for ISO/IEC 14496-3 Subpart 10 DST frames, shared between
 * [DstFrameHeaderParser] and [DstFrameDecoder] so steady-state frame decoding avoids allocations.
 */
internal class DstFrameHeaderState {
    val fSegCounts = IntArray(DstFrameDecoder.MAX_CHANNELS)
    val fSegLengths = Array(DstFrameDecoder.MAX_CHANNELS) { IntArray(MAX_FSEGS_PER_CH) }
    val pSegCounts = IntArray(DstFrameDecoder.MAX_CHANNELS)
    val pSegLengths = Array(DstFrameDecoder.MAX_CHANNELS) { IntArray(MAX_PSEGS_PER_CH) }

    val fMap = Array(DstFrameDecoder.MAX_CHANNELS) { IntArray(MAX_FSEGS_PER_CH) }
    val pMap = Array(DstFrameDecoder.MAX_CHANNELS) { IntArray(MAX_PSEGS_PER_CH) }
    val halfProb = BooleanArray(DstFrameDecoder.MAX_CHANNELS)
    val halfProbBits = IntArray(DstFrameDecoder.MAX_CHANNELS)

    val filterOrders = IntArray(DstFrameDecoder.MAX_TABLES)
    val filterByteGroups = IntArray(DstFrameDecoder.MAX_TABLES)
    val filterCoefs = Array(DstFrameDecoder.MAX_TABLES) { IntArray(DstFrameDecoder.MAX_PRED_ORDER) }
    val filterLut = Array(DstFrameDecoder.MAX_TABLES) { Array(MAX_PRED_GROUPS) { ShortArray(256) } }

    val ptableLens = IntArray(DstFrameDecoder.MAX_TABLES)
    val ptables = Array(DstFrameDecoder.MAX_TABLES) { IntArray(DstFrameDecoder.MAX_PTABLE_LEN) }

    fun isSingleSegment(channelCount: Int): Boolean {
        for (ch in 0 until channelCount) {
            if (fSegCounts[ch] != 1 || pSegCounts[ch] != 1) return false
        }
        return true
    }

    companion object {
        const val MAX_FSEGS_PER_CH: Int = 4
        const val MAX_PSEGS_PER_CH: Int = 8
        const val MAX_PRED_GROUPS: Int = DstFrameDecoder.MAX_PRED_ORDER / 8
    }
}

/**
 * Parses ISO/IEC 14496-3 Subpart 10 compressed DST frame headers (segmentation, table mappings,
 * HalfProb flags, FIR filter coefficient sets, and probability tables) into [DstFrameHeaderState].
 */
internal object DstFrameHeaderParser {

    private const val MIN_FSEG_BITS: Int = 1024
    private const val MIN_PSEG_BITS: Int = 32
    private const val MIN_FILTER_COEF: Int = -256
    private const val MAX_FILTER_COEF: Int = 255

    private val FILTER_CPRED_COEFS: Array<IntArray> = arrayOf(
        intArrayOf(-8),
        intArrayOf(-16, 8),
        intArrayOf(-9, -5, 6),
    )

    private val PTABLE_CPRED_COEFS: Array<IntArray> = arrayOf(
        intArrayOf(-8),
        intArrayOf(-16, 8),
        intArrayOf(-24, 24, -8),
    )

    fun parseCodedHeader(
        reader: DstBitstreamReader,
        channelCount: Int,
        bitsPerChannel: Int,
        state: DstFrameHeaderState,
    ) {
        val pSameSegAsF = reader.readBit() == 1
        readSegmentSet(
            reader = reader,
            channelCount = channelCount,
            bitsPerChannel = bitsPerChannel,
            maxSegsPerCh = DstFrameHeaderState.MAX_FSEGS_PER_CH,
            minSegBits = MIN_FSEG_BITS,
            segCounts = state.fSegCounts,
            segLengths = state.fSegLengths,
        )
        if (pSameSegAsF) {
            copySegments(channelCount, state.fSegCounts, state.fSegLengths, state.pSegCounts, state.pSegLengths)
        } else {
            readSegmentSet(
                reader = reader,
                channelCount = channelCount,
                bitsPerChannel = bitsPerChannel,
                maxSegsPerCh = DstFrameHeaderState.MAX_PSEGS_PER_CH,
                minSegBits = MIN_PSEG_BITS,
                segCounts = state.pSegCounts,
                segLengths = state.pSegLengths,
            )
        }

        val pSameMapAsF = reader.readBit() == 1
        val nrOfFilters = readTableMapping(reader, channelCount, state.fSegCounts, state.fMap)
        val nrOfPtables = if (pSameMapAsF) {
            if (!segmentsMatch(channelCount, state)) {
                throw DstDecodeException("DST PSameMapAsF=1 requires matching FSeg and PSeg counts")
            }
            copyMappings(channelCount, state.fSegCounts, state.fMap, state.pMap)
            nrOfFilters
        } else {
            readTableMapping(reader, channelCount, state.pSegCounts, state.pMap)
        }

        for (ch in 0 until channelCount) {
            state.halfProb[ch] = reader.readBit() == 1
        }

        readFilterCoefSets(reader, nrOfFilters, state)
        readProbabilityTables(reader, nrOfPtables, state)

        for (ch in 0 until channelCount) {
            val firstFilter = state.fMap[ch][0]
            state.halfProbBits[ch] = if (state.halfProb[ch]) state.filterOrders[firstFilter] else 0
        }
    }

    private fun readSegmentSet(
        reader: DstBitstreamReader,
        channelCount: Int,
        bitsPerChannel: Int,
        maxSegsPerCh: Int,
        minSegBits: Int,
        segCounts: IntArray,
        segLengths: Array<IntArray>,
    ) {
        val sameSegAllCh = reader.readBit() == 1
        val maxResolution = (bitsPerChannel / 8).coerceAtLeast(1)
        val resolutionBits = DstBitstreamReader.log2RoundUp(maxResolution)
        var resolution = 0

        for (ch in 0 until channelCount) {
            if (ch > 0 && sameSegAllCh) {
                val count0 = segCounts[0]
                segCounts[ch] = count0
                for (s in 0 until count0) {
                    segLengths[ch][s] = segLengths[0][s]
                }
                continue
            }

            var definedBits = 0
            var segIdx = 0
            var endOfChannel = false
            while (!endOfChannel) {
                if (segIdx >= maxSegsPerCh) {
                    throw DstDecodeException("DST channel $ch exceeds max segment count $maxSegsPerCh")
                }
                endOfChannel = if (segIdx < maxSegsPerCh - 1) reader.readBit() == 1 else true
                if (!endOfChannel) {
                    if (resolution == 0) {
                        resolution = reader.readBits(resolutionBits)
                        if (resolution <= 0 || resolution > maxResolution) {
                            throw DstDecodeException("Invalid DST segment resolution $resolution (max $maxResolution)")
                        }
                    }
                    val remainingForNonFinal = bitsPerChannel - definedBits - minSegBits
                    val maxUnits = remainingForNonFinal / resolution
                    if (maxUnits < 1) {
                        throw DstDecodeException("DST segment leaves insufficient bits for remaining segment")
                    }
                    val segUnits = reader.readBits(DstBitstreamReader.log2RoundUp(maxUnits))
                    if (segUnits <= 0 || segUnits > maxUnits) {
                        throw DstDecodeException("Invalid DST segment length units=$segUnits (max=$maxUnits)")
                    }
                    val segBits = segUnits * resolution
                    if (segBits < minSegBits || definedBits + segBits >= bitsPerChannel) {
                        throw DstDecodeException("DST segment length $segBits bits violates bounds")
                    }
                    segLengths[ch][segIdx] = segBits
                    definedBits += segBits
                    segIdx++
                } else {
                    val tailBits = bitsPerChannel - definedBits
                    if (tailBits <= 0) {
                        throw DstDecodeException("DST final segment has non-positive length $tailBits")
                    }
                    segLengths[ch][segIdx] = tailBits
                    definedBits += tailBits
                    segIdx++
                }
            }
            segCounts[ch] = segIdx
        }
    }

    private fun readTableMapping(
        reader: DstBitstreamReader,
        channelCount: Int,
        segCounts: IntArray,
        mapOut: Array<IntArray>,
    ): Int {
        val sameMapAllCh = reader.readBit() == 1
        var nrOfTables = 1
        mapOut[0][0] = 0

        for (ch in 0 until channelCount) {
            val segCount = segCounts[ch]
            if (ch > 0 && sameMapAllCh) {
                if (segCount != segCounts[0]) {
                    throw DstDecodeException("DST SameMapAllCh=1 requires equal segment counts across channels")
                }
                for (s in 0 until segCount) {
                    mapOut[ch][s] = mapOut[0][s]
                }
                continue
            }
            for (s in 0 until segCount) {
                if (ch == 0 && s == 0) continue
                val maxCandidates = (nrOfTables + 1).coerceAtMost(DstFrameDecoder.MAX_TABLES)
                val bits = DstBitstreamReader.log2RoundUp(maxCandidates)
                val tableIdx = if (bits > 0) reader.readBits(bits) else 0
                if (tableIdx > nrOfTables || tableIdx >= DstFrameDecoder.MAX_TABLES) {
                    throw DstDecodeException("Invalid DST table mapping index $tableIdx (tables=$nrOfTables)")
                }
                if (tableIdx == nrOfTables) {
                    nrOfTables++
                }
                mapOut[ch][s] = tableIdx
            }
        }
        return nrOfTables
    }

    private fun readFilterCoefSets(
        reader: DstBitstreamReader,
        nrOfFilters: Int,
        state: DstFrameHeaderState,
    ) {
        if (nrOfFilters !in 1..DstFrameDecoder.MAX_TABLES) {
            throw DstDecodeException("Invalid DST filter count: $nrOfFilters")
        }
        for (f in 0 until nrOfFilters) {
            val predOrder = reader.readBits(7) + 1
            if (predOrder !in 1..DstFrameDecoder.MAX_PRED_ORDER) {
                throw DstDecodeException("Invalid DST filter order: $predOrder")
            }
            state.filterOrders[f] = predOrder
            state.filterByteGroups[f] = (predOrder + 7) ushr 3
            val coefs = state.filterCoefs[f]
            if (reader.readBit() == 0) {
                for (i in 0 until predOrder) {
                    coefs[i] = reader.readSignedBits(9)
                }
            } else {
                val method = reader.readBits(2)
                if (method >= FILTER_CPRED_COEFS.size) {
                    throw DstDecodeException("Invalid DST filter prediction method: $method")
                }
                val cpred = FILTER_CPRED_COEFS[method]
                val order = cpred.size
                val rawCount = minOf(order, predOrder)
                for (i in 0 until rawCount) {
                    coefs[i] = reader.readSignedBits(9)
                }
                val m = reader.readBits(3)
                for (i in rawCount until predOrder) {
                    var sum = 0
                    for (k in 0 until order) sum += cpred[k] * coefs[i - 1 - k]
                    val decoded = -((sum + 4) shr 3) + reader.readRiceSigned(m)
                    if (decoded !in MIN_FILTER_COEF..MAX_FILTER_COEF) {
                        throw DstDecodeException("DST filter coefficient out of 9-bit signed range: $decoded")
                    }
                    coefs[i] = decoded
                }
            }
            buildFilterLut(f, predOrder, state)
        }
    }

    private fun buildFilterLut(filterIndex: Int, predOrder: Int, state: DstFrameHeaderState) {
        val coefs = state.filterCoefs[filterIndex]
        val groups = state.filterByteGroups[filterIndex]
        val lut = state.filterLut[filterIndex]
        for (g in 0 until groups) {
            val baseTap = g shl 3
            val tapsInGroup = minOf(8, predOrder - baseTap)
            val table = lut[g]
            for (byteVal in 0 until 256) {
                var acc = 0
                for (bit in 0 until tapsInGroup) {
                    val coef = coefs[baseTap + bit]
                    acc += if (((byteVal ushr bit) and 1) != 0) coef else -coef
                }
                table[byteVal] = acc.toShort()
            }
        }
    }

    private fun readProbabilityTables(
        reader: DstBitstreamReader,
        nrOfPtables: Int,
        state: DstFrameHeaderState,
    ) {
        if (nrOfPtables !in 1..DstFrameDecoder.MAX_TABLES) {
            throw DstDecodeException("Invalid DST probability table count: $nrOfPtables")
        }
        for (t in 0 until nrOfPtables) {
            val len = reader.readBits(6) + 1
            if (len !in 1..DstFrameDecoder.MAX_PTABLE_LEN) {
                throw DstDecodeException("Invalid DST probability table length: $len")
            }
            state.ptableLens[t] = len
            val table = state.ptables[t]
            if (reader.readBit() == 0) {
                for (i in 0 until len) {
                    table[i] = reader.readBits(7) + 1
                }
            } else {
                val method = reader.readBits(2)
                if (method >= PTABLE_CPRED_COEFS.size) {
                    throw DstDecodeException("Invalid DST probability prediction method: $method")
                }
                val cpred = PTABLE_CPRED_COEFS[method]
                val order = cpred.size
                val rawCount = minOf(order, len)
                for (i in 0 until rawCount) {
                    table[i] = reader.readBits(7)
                }
                val m = reader.readBits(3)
                for (i in rawCount until len) {
                    var sum = 0
                    for (k in 0 until order) sum += cpred[k] * table[i - 1 - k]
                    val decoded = -((sum + 4) shr 3) + reader.readRiceSigned(m)
                    if (decoded !in 0..127) {
                        throw DstDecodeException("DST probability table entry out of range: $decoded")
                    }
                    table[i] = decoded
                }
                for (i in 0 until len) table[i] = table[i] + 1
            }
        }
    }

    private fun segmentsMatch(channelCount: Int, state: DstFrameHeaderState): Boolean {
        for (ch in 0 until channelCount) {
            if (state.fSegCounts[ch] != state.pSegCounts[ch]) return false
        }
        return true
    }

    private fun copySegments(
        channelCount: Int,
        srcCounts: IntArray,
        srcLengths: Array<IntArray>,
        dstCounts: IntArray,
        dstLengths: Array<IntArray>,
    ) {
        for (ch in 0 until channelCount) {
            val n = srcCounts[ch]
            dstCounts[ch] = n
            for (s in 0 until n) dstLengths[ch][s] = srcLengths[ch][s]
        }
    }

    private fun copyMappings(
        channelCount: Int,
        segCounts: IntArray,
        srcMap: Array<IntArray>,
        dstMap: Array<IntArray>,
    ) {
        for (ch in 0 until channelCount) {
            for (s in 0 until segCounts[ch]) dstMap[ch][s] = srcMap[ch][s]
        }
    }
}
