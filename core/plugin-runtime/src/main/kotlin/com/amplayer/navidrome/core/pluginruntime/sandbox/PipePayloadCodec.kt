package com.amplayer.navidrome.core.pluginruntime.sandbox

import android.os.ParcelFileDescriptor
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Length-prefixed `ParcelFileDescriptor` pipe transport for moving arbitrarily large JSON/script
 * payloads across Android's Binder boundary without hitting the 1 MiB Binder transaction limit
 * or deadlocking on Linux's 64 KiB pipe buffer.
 */
internal object PipePayloadCodec {

    const val MAX_IPC_PAYLOAD_BYTES: Int = 12 * 1024 * 1024

    private val writerExecutor: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "weilox-pipe-writer").apply { isDaemon = true }
    }

    /**
     * Creates a pipe, starts streaming length-prefixed [payload] on a background daemon thread,
     * and returns the readable [ParcelFileDescriptor] for immediate handoff across Binder.
     */
    fun createReadablePipe(payload: ByteArray): ParcelFileDescriptor {
        require(payload.size <= MAX_IPC_PAYLOAD_BYTES) {
            "IPC payload (${payload.size} bytes) exceeds limit ($MAX_IPC_PAYLOAD_BYTES bytes)"
        }
        val pipe = ParcelFileDescriptor.createPipe()
        val readEnd = pipe[0]
        val writeEnd = pipe[1]
        writerExecutor.execute {
            runCatching {
                writeFramedBytes(writeEnd, payload)
            }.onFailure {
                runCatching { writeEnd.close() }
            }
        }
        return readEnd
    }

    /**
     * Writes length-prefixed [payload] directly to [writeEnd] and closes [writeEnd].
     */
    fun writeFramedBytes(writeEnd: ParcelFileDescriptor, payload: ByteArray) {
        require(payload.size <= MAX_IPC_PAYLOAD_BYTES) {
            "IPC payload (${payload.size} bytes) exceeds limit ($MAX_IPC_PAYLOAD_BYTES bytes)"
        }
        ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { rawOut ->
            val dataOut = DataOutputStream(rawOut)
            dataOut.writeInt(payload.size)
            dataOut.write(payload)
            dataOut.flush()
        }
    }

    /**
     * Reads a length-prefixed frame from [readEnd] with a strict [maxBytes] cap and closes [readEnd].
     */
    fun readFramedBytes(
        readEnd: ParcelFileDescriptor,
        maxBytes: Int = MAX_IPC_PAYLOAD_BYTES,
    ): ByteArray {
        ParcelFileDescriptor.AutoCloseInputStream(readEnd).use { rawIn ->
            val dataIn = DataInputStream(rawIn)
            val length = dataIn.readInt()
            if (length < 0 || length > maxBytes) {
                throw IOException("Invalid IPC frame length: $length (max $maxBytes)")
            }
            val bytes = ByteArray(length)
            dataIn.readFully(bytes)
            return bytes
        }
    }
}
