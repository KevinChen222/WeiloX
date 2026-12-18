package com.amplayer.navidrome.core.playback.stream.sabr

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.SampleQueue
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.Loader
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Media3 [MediaPeriod] driving a single fixed audio track over [SabrSessionController] ->
 * [SabrSegmentDemuxer] (`FragmentedMp4Extractor` / `MatroskaExtractor`) -> [SampleQueue].
 *
 * Threading model (strictly matching Media3 `ProgressiveMediaPeriod` / `ChunkSampleStream`):
 * - All [MediaPeriod] & [SampleStream] calls execute on ExoPlayer's playback thread.
 * - Exactly one [SabrLoadable] runs at a time on [Loader]'s dedicated background thread, writing
 *   demuxed audio samples into [SampleQueue] (single-producer / single-consumer).
 * - Out-of-range seeks cancel any in-flight OkHttp call immediately, bump the session generation,
 *   defer [SampleQueue.reset] until `onLoadCanceled` if a load was active, and restart from the
 *   target timestamp with an Opus-safe 100ms pre-roll margin.
 * - EOF is signaled to downstream decoders ONLY when BOTH protocol EOF is confirmed AND
 *   [SampleQueue] has drained every buffered sample.
 */
@UnstableApi
internal class SabrMediaPeriod(
    allocator: Allocator,
    private val session: SabrSessionController,
    private val onDurationDiscoveredUs: (Long) -> Unit,
    private val playbackThreadPoster: ((() -> Unit) -> Unit)? = null,
) : MediaPeriod, Loader.Callback<SabrMediaPeriod.SabrLoadable>, Loader.ReleaseCallback {

    internal class SabrLoadable(
        val loadGeneration: Long,
        private val playbackPositionMs: Long,
        private val playbackSpeed: Float,
        private val session: SabrSessionController,
        private val demuxer: SabrSegmentDemuxer,
        private val onDurationDiscoveredMs: (Long) -> Unit,
    ) : Loader.Loadable {
        private val canceled = AtomicBoolean(false)

        @Volatile
        var outcome: SabrFetchStepOutcome = SabrFetchStepOutcome.CANCELED
            private set

        @Volatile
        var resolvedFormat: Format? = null
            private set

        override fun cancelLoad() {
            canceled.set(true)
            session.cancelCurrentCall()
        }

        @Throws(IOException::class)
        override fun load() {
            if (canceled.get() || session.currentGeneration != loadGeneration) {
                outcome = SabrFetchStepOutcome.CANCELED
                return
            }
            val sink = object : SabrSegmentSink {
                override fun onFormatMetadata(durationMs: Long, endSegmentNum: Long, mimeType: String?) {
                    if (durationMs > 0L && !canceled.get() && session.currentGeneration == loadGeneration) {
                        onDurationDiscoveredMs(durationMs)
                    }
                }

                override fun onInitSegment(rawBytes: ByteArray, compressionType: Int) {
                    if (canceled.get() || session.currentGeneration != loadGeneration) return
                    resolvedFormat = demuxer.consumeInitSegment(rawBytes, compressionType)
                }

                override fun onMediaSegment(header: SabrMediaHeader, rawBytes: ByteArray, compressionType: Int) {
                    if (canceled.get() || session.currentGeneration != loadGeneration) return
                    val result = demuxer.consumeMediaSegment(rawBytes, compressionType)
                    if (result.resolvedFormat != null) {
                        resolvedFormat = result.resolvedFormat
                    }
                }
            }
            outcome = session.fetchNextBatch(
                expectedGeneration = loadGeneration,
                playbackPositionMs = playbackPositionMs,
                playbackSpeed = playbackSpeed,
                sink = sink,
                isCanceled = canceled::get,
            )
            if (resolvedFormat == null) {
                resolvedFormat = demuxer.resolvedFormat
            }
        }
    }

    private val sampleQueue: SampleQueue = SampleQueue.createWithoutDrm(allocator)
    private val demuxer: SabrSegmentDemuxer = SabrSegmentDemuxer(
        container = session.selectedTrack.container,
        manifestFormat = session.selectedTrack.buildManifestFormat(),
        audioTrackOutput = sampleQueue,
    )
    private val loader: Loader = Loader("SabrMediaPeriod")

    private var playbackHandler: Handler? = null
    private var callback: MediaPeriod.Callback? = null
    private var prepared: Boolean = false
    private var released: Boolean = false
    private var trackGroups: TrackGroupArray = TrackGroupArray.EMPTY
    private var trackSelected: Boolean = false
    private var activeStream: SabrSampleStream? = null

    private var loadingFinished: Boolean = false
    private var fatalError: IOException? = null
    private var lastSeekPositionUs: Long = 0L
    private var pendingResetPositionUs: Long = C.TIME_UNSET
    private var lastPlaybackSpeed: Float = 1.0f

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        this.callback = callback
        if (playbackThreadPoster == null) {
            playbackHandler = Handler(Looper.myLooper() ?: Looper.getMainLooper())
        }
        val safePositionUs = positionUs.coerceAtLeast(0L)
        lastSeekPositionUs = safePositionUs
        sampleQueue.setStartTimeUs(seekPrerollStartUs(safePositionUs))
        if (safePositionUs > 0L) {
            session.onOutOfRangeSeek(safePositionUs / 1_000L)
        }
        startNextLoad(playbackPositionUs = safePositionUs, playbackSpeed = lastPlaybackSpeed)
    }

    @Throws(IOException::class)
    override fun maybeThrowPrepareError() {
        fatalError?.let { throw it }
        sampleQueue.maybeThrowError()
        loader.maybeThrowError()
    }

    override fun getTrackGroups(): TrackGroupArray = trackGroups

    override fun selectTracks(
        selections: Array<out ExoTrackSelection?>,
        mayRetainStreamFlags: BooleanArray,
        streams: Array<SampleStream?>,
        streamResetFlags: BooleanArray,
        positionUs: Long,
    ): Long {
        for (i in selections.indices) {
            if (streams[i] != null && (selections[i] == null || !mayRetainStreamFlags[i])) {
                streams[i] = null
                activeStream = null
                trackSelected = false
            }
            if (streams[i] == null && selections[i] != null) {
                val stream = SabrSampleStream()
                streams[i] = stream
                activeStream = stream
                streamResetFlags[i] = true
                trackSelected = true
            }
        }
        return positionUs
    }

    override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) {
        if (!trackSelected || pendingResetPositionUs != C.TIME_UNSET) return
        sampleQueue.discardTo(positionUs, toKeyframe, /* stopAtReadPosition = */ true)
    }

    override fun readDiscontinuity(): Long = C.TIME_UNSET

    override fun seekToUs(positionUs: Long): Long {
        val targetUs = positionUs.coerceAtLeast(0L)
        lastSeekPositionUs = targetUs

        if (pendingResetPositionUs == C.TIME_UNSET && tryInBufferSeek(targetUs)) {
            return targetUs
        }

        // Out-of-range seek: fence previous generation and reset SampleQueue safely.
        loadingFinished = false
        fatalError = null
        loader.clearFatalError()
        session.onOutOfRangeSeek(targetUs / 1_000L)

        if (loader.isLoading) {
            pendingResetPositionUs = targetUs
            loader.cancelLoading()
        } else {
            resetQueueAndStartLoad(targetUs)
        }
        return targetUs
    }

    override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long =
        positionUs.coerceAtLeast(0L)

    override fun getBufferedPositionUs(): Long {
        if (loadingFinished) return C.TIME_END_OF_SOURCE
        if (pendingResetPositionUs != C.TIME_UNSET) return pendingResetPositionUs
        val largestQueuedUs = sampleQueue.largestQueuedTimestampUs
        if (largestQueuedUs == Long.MIN_VALUE) {
            return lastSeekPositionUs
        }
        return maxOf(lastSeekPositionUs, largestQueuedUs)
    }

    override fun getNextLoadPositionUs(): Long {
        if (loadingFinished) return C.TIME_END_OF_SOURCE
        if (pendingResetPositionUs != C.TIME_UNSET) return pendingResetPositionUs
        return getBufferedPositionUs()
    }

    override fun continueLoading(loadingInfo: LoadingInfo): Boolean {
        if (released || loadingFinished || fatalError != null || loader.hasFatalError()) {
            return false
        }
        if (loader.isLoading || pendingResetPositionUs != C.TIME_UNSET) {
            return false
        }
        val speed = loadingInfo.playbackSpeed
        if (speed.isFinite() && speed > 0f) {
            lastPlaybackSpeed = speed
        }
        val posUs = loadingInfo.playbackPositionUs.coerceAtLeast(0L)
        startNextLoad(playbackPositionUs = posUs, playbackSpeed = lastPlaybackSpeed)
        return true
    }

    override fun isLoading(): Boolean = loader.isLoading

    override fun reevaluateBuffer(positionUs: Long) = Unit

    fun release() {
        if (released) return
        released = true
        callback = null
        playbackHandler?.removeCallbacksAndMessages(null)
        playbackHandler = null
        session.release()
        sampleQueue.preRelease()
        loader.release(/* callback = */ this)
    }

    override fun onLoaderReleased() {
        demuxer.release()
        sampleQueue.release()
    }

    override fun onLoadCompleted(
        loadable: SabrLoadable,
        elapsedRealtimeMs: Long,
        loadDurationMs: Long,
    ) {
        if (released) return
        if (pendingResetPositionUs != C.TIME_UNSET) {
            val targetUs = pendingResetPositionUs
            pendingResetPositionUs = C.TIME_UNSET
            resetQueueAndStartLoad(targetUs)
            return
        }
        if (loadable.loadGeneration != session.currentGeneration) {
            return
        }

        if (loadable.outcome == SabrFetchStepOutcome.END_OF_STREAM || session.isProtocolEofReached) {
            loadingFinished = true
        }

        if (!prepared) {
            val format = loadable.resolvedFormat ?: sampleQueue.upstreamFormat
            if (format == null && loadingFinished) {
                fatalError = SabrSessionException(
                    kind = SabrErrorKind.PROTOCOL_ERROR,
                    correlationId = session.correlationId,
                    stage = "prepare_empty",
                    detail = "SABR stream ended without an audio initialization segment",
                )
                return
            }
            if (format != null) {
                trackGroups = TrackGroupArray(TrackGroup("sabr-audio", format))
                prepared = true
                callback?.onPrepared(this)
                return
            }
            // No format discovered yet (rare edge case) and not EOF: continue loading.
            startNextLoad(playbackPositionUs = lastSeekPositionUs, playbackSpeed = lastPlaybackSpeed)
            return
        }

        callback?.onContinueLoadingRequested(this)
    }

    override fun onLoadCanceled(
        loadable: SabrLoadable,
        elapsedRealtimeMs: Long,
        loadDurationMs: Long,
        released: Boolean,
    ) {
        if (this.released || released) return
        if (pendingResetPositionUs != C.TIME_UNSET) {
            val targetUs = pendingResetPositionUs
            pendingResetPositionUs = C.TIME_UNSET
            resetQueueAndStartLoad(targetUs)
        }
    }

    override fun onLoadError(
        loadable: SabrLoadable,
        elapsedRealtimeMs: Long,
        loadDurationMs: Long,
        error: IOException,
        errorCount: Int,
    ): Loader.LoadErrorAction {
        if (released) return Loader.DONT_RETRY
        if (pendingResetPositionUs != C.TIME_UNSET) {
            val targetUs = pendingResetPositionUs
            pendingResetPositionUs = C.TIME_UNSET
            resetQueueAndStartLoad(targetUs)
            return Loader.DONT_RETRY
        }
        if (loadable.loadGeneration != session.currentGeneration) {
            return Loader.DONT_RETRY
        }
        fatalError = error
        return Loader.DONT_RETRY_FATAL
    }

    private fun tryInBufferSeek(targetUs: Long): Boolean {
        val firstUs = sampleQueue.firstTimestampUs
        val largestUs = sampleQueue.largestQueuedTimestampUs
        if (firstUs == Long.MIN_VALUE || largestUs == Long.MIN_VALUE) return false
        if (targetUs < firstUs || targetUs > largestUs) return false
        return sampleQueue.seekTo(targetUs, /* allowTimeBeyondBuffer = */ false)
    }

    private fun resetQueueAndStartLoad(targetUs: Long) {
        sampleQueue.reset(/* resetUpstreamFormat = */ false)
        sampleQueue.setStartTimeUs(seekPrerollStartUs(targetUs))
        startNextLoad(playbackPositionUs = targetUs, playbackSpeed = lastPlaybackSpeed)
        if (prepared) {
            callback?.onContinueLoadingRequested(this)
        }
    }

    private fun startNextLoad(playbackPositionUs: Long, playbackSpeed: Float) {
        val gen = session.currentGeneration
        val loadable = SabrLoadable(
            loadGeneration = gen,
            playbackPositionMs = (playbackPositionUs / 1_000L).coerceAtLeast(0L),
            playbackSpeed = playbackSpeed,
            session = session,
            demuxer = demuxer,
            onDurationDiscoveredMs = { durationMs ->
                postOnPlaybackThread {
                    if (!released && session.currentGeneration == gen) {
                        onDurationDiscoveredUs(durationMs * 1_000L)
                    }
                }
            },
        )
        loader.startLoading(loadable, /* callback = */ this, /* defaultMinRetryCount = */ 0)
    }

    private fun postOnPlaybackThread(block: () -> Unit) {
        val customPoster = playbackThreadPoster
        if (customPoster != null) {
            customPoster(block)
        } else {
            playbackHandler?.post(block)
        }
    }

    private fun suppressRead(): Boolean = pendingResetPositionUs != C.TIME_UNSET

    private inner class SabrSampleStream : SampleStream {
        override fun isReady(): Boolean = !suppressRead() && sampleQueue.isReady(loadingFinished)

        @Throws(IOException::class)
        override fun maybeThrowError() {
            fatalError?.let { throw it }
            sampleQueue.maybeThrowError()
            loader.maybeThrowError()
        }

        override fun readData(
            formatHolder: FormatHolder,
            buffer: DecoderInputBuffer,
            readFlags: Int,
        ): Int {
            if (suppressRead()) return C.RESULT_NOTHING_READ
            return sampleQueue.read(formatHolder, buffer, readFlags, loadingFinished)
        }

        override fun skipData(positionUs: Long): Int {
            if (suppressRead()) return 0
            val skipCount = sampleQueue.getSkipCount(positionUs, loadingFinished)
            sampleQueue.skip(skipCount)
            return skipCount
        }
    }

    companion object {
        /** 100ms pre-roll window preserves Opus 80ms seek pre-roll cleanly on out-of-range seeks. */
        internal const val SEEK_PREROLL_US: Long = 100_000L

        internal fun seekPrerollStartUs(targetPositionUs: Long): Long =
            (targetPositionUs - SEEK_PREROLL_US).coerceAtLeast(0L)
    }
}
