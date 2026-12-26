package com.amplayer.navidrome.core.playback.media.dsd

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.amplayer.navidrome.core.mediacontainer.SacdEncryptedIsoException
import com.amplayer.navidrome.core.mediacontainer.SacdIsoPlaybackPath
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.URI

/**
 * Virtual-track [DataSource] for `local-sacd:v1:...` URIs.
 *
 * Exposes a bounded virtual stream consisting of a 64-byte `"WLXSACD1"` track descriptor header
 * followed by the exact physical sector range `[startLsn * sectorSize, (startLsn + lengthLsn) * sectorSize)`
 * of the underlying `.iso` file (`file://` or Android SAF `content://`). Strictly enforces track
 * end boundaries so playback never bleeds into adjacent tracks, and immediately rejects encrypted
 * SACD images with [SacdEncryptedIsoException].
 */
@UnstableApi
internal class SacdIsoDataSource internal constructor(
    private val openUpstream: (sourceUri: String, physicalOffset: Long, length: Long) -> UpstreamSliceReader,
) : BaseDataSource(/* isNetwork = */ false) {

    internal interface UpstreamSliceReader : Closeable {
        fun read(buffer: ByteArray, offset: Int, length: Int): Int
    }

    constructor(
        fileDataSourceFactory: DataSource.Factory,
        contentDataSourceFactory: DataSource.Factory?,
    ) : this(
        openUpstream = { sourceUri, physicalOffset, length ->
            openMedia3Upstream(
                sourceUri = sourceUri,
                physicalOffset = physicalOffset,
                length = length,
                fileDataSourceFactory = fileDataSourceFactory,
                contentDataSourceFactory = contentDataSourceFactory,
            )
        },
    )

    private var activeUri: Uri? = null
    private var upstream: UpstreamSliceReader? = null
    private var headerBytes: ByteArray = ByteArray(0)
    private var virtualPosition: Long = 0L
    private var bytesRemaining: Long = 0L
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val length = openVirtual(
            rawUri = dataSpec.uri.toString(),
            position = dataSpec.position,
            length = dataSpec.length,
        )
        activeUri = dataSpec.uri
        transferStarted(dataSpec)
        return length
    }

    internal fun openVirtual(
        rawUri: String,
        position: Long = 0L,
        length: Long = C.LENGTH_UNSET.toLong(),
    ): Long {
        val sacdPath = SacdIsoPlaybackPath.decode(rawUri)
            ?: throw IOException("Invalid SACD virtual track URI")
        if (sacdPath.encrypted) {
            throw IOException(
                "Encrypted SACD ISO playback is not supported",
                SacdEncryptedIsoException("Encrypted SACD ISO playback is not supported"),
            )
        }

        val header = sacdPath.toStreamHeaderBytes()
        val totalVirtualLength = header.size.toLong() + sacdPath.trackByteLength
        if (position < 0L || position > totalVirtualLength) {
            throw IOException("SACD virtual track seek position $position out of range 0..$totalVirtualLength")
        }

        val maxAvailable = totalVirtualLength - position
        val boundedLength = if (length != C.LENGTH_UNSET.toLong()) {
            minOf(length, maxAvailable)
        } else {
            maxAvailable
        }

        val payloadStartInTrack = (position - header.size.toLong()).coerceAtLeast(0L)
        val headerContribution = (header.size.toLong() - position).coerceAtLeast(0L)
        val payloadBytesToRead = (boundedLength - headerContribution).coerceAtLeast(0L)

        val delegate = if (payloadBytesToRead > 0L) {
            openUpstream(
                sacdPath.sourceUri,
                sacdPath.trackStartByteOffset + payloadStartInTrack,
                payloadBytesToRead,
            )
        } else {
            null
        }

        headerBytes = header
        upstream = delegate
        virtualPosition = position
        bytesRemaining = boundedLength
        opened = true
        return boundedLength
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT

        val capped = minOf(length.toLong(), bytesRemaining).toInt()
        if (virtualPosition < headerBytes.size.toLong()) {
            val headerOffset = virtualPosition.toInt()
            val copyCount = minOf(capped, headerBytes.size - headerOffset)
            headerBytes.copyInto(buffer, offset, headerOffset, headerOffset + copyCount)
            virtualPosition += copyCount.toLong()
            bytesRemaining -= copyCount.toLong()
            bytesTransferred(copyCount)
            return copyCount
        }

        val delegate = upstream ?: return C.RESULT_END_OF_INPUT
        val read = delegate.read(buffer, offset, capped)
        if (read == C.RESULT_END_OF_INPUT || read <= 0) {
            bytesRemaining = 0L
            return C.RESULT_END_OF_INPUT
        }
        virtualPosition += read.toLong()
        bytesRemaining -= read.toLong()
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = activeUri

    override fun close() {
        val delegate = upstream
        upstream = null
        activeUri = null
        bytesRemaining = 0L
        virtualPosition = 0L
        try {
            delegate?.close()
        } finally {
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    private companion object {
        fun openMedia3Upstream(
            sourceUri: String,
            physicalOffset: Long,
            length: Long,
            fileDataSourceFactory: DataSource.Factory,
            contentDataSourceFactory: DataSource.Factory?,
        ): UpstreamSliceReader {
            val (delegate, physicalUri) = if (sourceUri.startsWith("content://", ignoreCase = true)) {
                val factory = contentDataSourceFactory
                    ?: throw IOException("ContentDataSource factory is not configured for SACD ISO")
                factory.createDataSource() to Uri.parse(sourceUri)
            } else {
                val file = runCatching {
                    if (sourceUri.startsWith("file:", ignoreCase = true)) File(URI(sourceUri)) else File(sourceUri)
                }.getOrElse {
                    File(sourceUri.removePrefix("file://").removePrefix("file:"))
                }
                fileDataSourceFactory.createDataSource() to Uri.fromFile(file)
            }
            val upstreamSpec = DataSpec.Builder()
                .setUri(physicalUri)
                .setPosition(physicalOffset)
                .setLength(length)
                .build()
            delegate.open(upstreamSpec)
            return object : UpstreamSliceReader {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    delegate.read(buffer, offset, length)
                override fun close() = delegate.close()
            }
        }
    }
}
