package com.metagemini.live.gallery

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.ParcelFileDescriptor
import android.util.Log
import com.metagemini.live.glasses.HevcNalParser
import com.metagemini.live.glasses.HevcParameterSetCollector
import com.metagemini.live.glasses.LiveRecordingFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Records the live glasses camera stream to an MP4 in Movies/MetaGlasses.
 *
 * Audio is intentionally omitted: duplicating the live 16 kHz Bluetooth HFP capture into AAC
 * would contend with Gemini Live mic ownership. Video-only MP4 keeps conversation audio stable.
 */
class GalleryVideoRecorder(
    private val mediaStore: GalleryMediaStore,
    private val stateMachine: VideoRecordingStateMachine = VideoRecordingStateMachine(),
) : com.metagemini.live.glasses.VideoRecordingPort {

    private val lock = Any()
    private val hevcCsd = HevcParameterSetCollector()
    private val ptsNormalizer = RecordingPtsNormalizer()
    private val frameQueue = ArrayBlockingQueue<LiveRecordingFrame>(FRAME_QUEUE_CAPACITY)
    private val workerRunning = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "GalleryVideoRecorder").apply { isDaemon = true }
    }

    private var pendingItem: PendingGalleryItem? = null
    private var parcelFd: ParcelFileDescriptor? = null
    private var muxer: MediaMuxer? = null
    private var encoder: RecordingH264Encoder? = null
    private var trackIndex = -1
    private var muxerStarted = false
    private var wroteSample = false
    private var usingHevc = false
    private var hevcSawKeyframe = false
    private var framesOffered = 0
    private var framesEncoded = 0
    private var framesDropped = 0
    private var muxedSamples = 0

    override val isRecording: Boolean
        get() = stateMachine.isRecording

    val elapsedMs: Long
        get() = stateMachine.elapsedMs()

    override suspend fun start(cameraAvailable: Boolean, liveSessionActive: Boolean): RecordingCommandResult {
        return withContext(Dispatchers.IO) {
            synchronized(lock) {
                val decision = stateMachine.start(cameraAvailable, liveSessionActive)
                if (!decision.ok || decision.alreadyInState) {
                    return@withContext decision
                }
                try {
                    resetStatsLocked()
                    openPendingOutput(decision.displayName ?: GalleryMediaNames.videoFileName(System.currentTimeMillis()))
                    startWorkerLocked()
                    Log.i(TAG, "Gallery recording started file=${pendingItem?.displayName} path=${pendingItem?.relativePath}")
                    decision.copy(message = "Video recording started. Saving a video-only MP4 to Gallery.")
                } catch (t: Throwable) {
                    Log.e(TAG, "Failed to start Gallery recording", t)
                    abortLocked()
                    stateMachine.markIdle()
                    RecordingCommandResult(
                        ok = false,
                        status = stateMachine.status,
                        message = "Unable to start video recording: ${t.message ?: t.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun offerFrame(frame: LiveRecordingFrame) {
        if (!stateMachine.isRecording) return
        framesOffered++
        if (!frameQueue.offer(frame)) {
            frameQueue.poll()
            framesDropped++
            frameQueue.offer(frame)
        }
    }

    override suspend fun stop(reason: RecordingFinalizeReason): RecordingCommandResult {
        return withContext(Dispatchers.IO) {
            synchronized(lock) {
                stopWorkerLocked()
                drainQueuedFramesLocked()
                val begin = stateMachine.beginStop(reason)
                if (begin.alreadyInState && stateMachine.status == VideoRecordingStatus.IDLE) {
                    return@withContext begin
                }
                if (begin.alreadyInState && stateMachine.status == VideoRecordingStatus.FINALIZING) {
                    return@withContext begin
                }
                val durationMs = begin.durationMs
                val displayName = begin.displayName
                val summary = statsSummary(durationMs)
                try {
                    encoder?.finish()
                    encoder = null
                    if (!RecordingFinalizePolicy.shouldStopMuxer(muxerStarted, wroteSample)) {
                        pendingItem?.abort()
                        Log.w(TAG, "Gallery recording aborted before samples were written; $summary")
                        releaseMuxerLocked()
                        stateMachine.markIdle()
                        return@withContext RecordingCommandResult(
                            ok = reason != RecordingFinalizeReason.USER_STOP,
                            status = VideoRecordingStatus.IDLE,
                            message = "Recording stopped before any video frames were written; Gallery entry discarded. $summary",
                            durationMs = durationMs,
                            displayName = displayName,
                        )
                    }
                    try {
                        muxer?.stop()
                    } catch (t: Throwable) {
                        Log.e(TAG, "muxer.stop() failed; aborting pending Gallery video; $summary", t)
                        pendingItem?.abort()
                        releaseMuxerLocked()
                        stateMachine.markIdle()
                        return@withContext RecordingCommandResult(
                            ok = false,
                            status = VideoRecordingStatus.IDLE,
                            message = "Failed to finalize video recording: ${t.message ?: t.javaClass.simpleName}",
                            durationMs = durationMs,
                            displayName = displayName,
                        )
                    }
                    pendingItem?.publish()
                    val dropNote = if (framesDropped > 0) " Dropped $framesDropped frames." else ""
                    Log.i(TAG, "Gallery recording saved ${pendingItem?.relativePath}/${displayName}; $summary")
                    releaseMuxerLocked()
                    stateMachine.markIdle()
                    RecordingCommandResult(
                        ok = true,
                        status = VideoRecordingStatus.IDLE,
                        message = "Saved ${durationMs / 1000.0}s video to Gallery as Movies/MetaGlasses/${displayName ?: "video.mp4"}.$dropNote",
                        durationMs = durationMs,
                        displayName = displayName,
                    )
                } catch (t: Throwable) {
                    Log.e(TAG, "Failed to finalize Gallery recording; $summary", t)
                    abortLocked()
                    stateMachine.markIdle()
                    RecordingCommandResult(
                        ok = false,
                        status = VideoRecordingStatus.IDLE,
                        message = "Failed to finalize video recording: ${t.message ?: t.javaClass.simpleName}",
                        durationMs = durationMs,
                        displayName = displayName,
                    )
                }
            }
        }
    }

    suspend fun release() {
        stop(RecordingFinalizeReason.STOP_LIVE_SESSION)
        worker.shutdownNow()
    }

    private fun startWorkerLocked() {
        if (!workerRunning.compareAndSet(false, true)) return
        worker.execute {
            while (workerRunning.get()) {
                val frame = try {
                    frameQueue.poll(50, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    break
                } ?: continue
                synchronized(lock) {
                    if (!stateMachine.isRecording) return@synchronized
                    try {
                        when (frame) {
                            is LiveRecordingFrame.Yuv -> offerYuv(frame)
                            is LiveRecordingFrame.Hevc -> offerHevc(frame)
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "Dropping recording frame: ${t.message}")
                    }
                }
            }
        }
    }

    private fun stopWorkerLocked() {
        workerRunning.set(false)
    }

    private fun drainQueuedFramesLocked() {
        while (true) {
            val frame = frameQueue.poll() ?: break
            try {
                when (frame) {
                    is LiveRecordingFrame.Yuv -> offerYuv(frame)
                    is LiveRecordingFrame.Hevc -> offerHevc(frame)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Dropping queued recording frame: ${t.message}")
            }
        }
    }

    private fun openPendingOutput(baseDisplayName: String) {
        var lastError: Throwable? = null
        repeat(MAX_NAME_ATTEMPTS) { attempt ->
            val displayName = GalleryMediaNames.uniqueDisplayName(baseDisplayName, attempt)
            try {
                val item = mediaStore.createPending(
                    kind = GalleryMediaKind.VIDEO,
                    displayName = displayName,
                    mimeType = GalleryMediaNames.VIDEO_MIME_TYPE,
                    relativePath = GalleryMediaNames.VIDEO_RELATIVE_PATH,
                )
                pendingItem = item
                val pfd = mediaStore.openWriteDescriptor(item)
                parcelFd = pfd
                muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                trackIndex = -1
                muxerStarted = false
                wroteSample = false
                usingHevc = false
                hevcSawKeyframe = false
                hevcCsd.reset()
                ptsNormalizer.reset()
                frameQueue.clear()
                return
            } catch (t: Throwable) {
                lastError = t
                runCatching { pendingItem?.abort() }
                pendingItem = null
            }
        }
        throw lastError ?: IllegalStateException("Unable to create Gallery video entry")
    }

    private fun offerYuv(frame: LiveRecordingFrame.Yuv) {
        if (usingHevc) return
        val encoder = encoder ?: RecordingH264Encoder(
            onFormat = { format -> startMuxerWithFormat(format) },
            onSample = { buffer, info -> writeSample(buffer, info) },
        ).also { encoder = it }
        val encoded = encoder.encodeI420(
            frame.i420,
            frame.width,
            frame.height,
            ptsNormalizer.normalize(frame.presentationTimeUs),
        )
        if (encoded) {
            framesEncoded++
        } else {
            framesDropped++
        }
    }

    private fun offerHevc(frame: LiveRecordingFrame.Hevc) {
        usingHevc = true
        val annexB = HevcNalParser.normalizeToAnnexB(frame.data)
        hevcCsd.offer(annexB)
        if (!muxerStarted) {
            val csd = hevcCsd.complete() ?: return
            val format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_HEVC,
                frame.width.coerceAtLeast(1),
                frame.height.coerceAtLeast(1),
            )
            format.setByteBuffer("csd-0", ByteBuffer.wrap(csd))
            startMuxerWithFormat(format)
        }
        if (frame.isCodecConfig) return
        if (!hevcSawKeyframe) {
            if (!HevcNalParser.containsIrap(annexB)) return
            hevcSawKeyframe = true
        }
        val sample = AnnexBSampleConverter.toMuxerAnnexBSample(
            annexB = annexB,
            dropParameterSets = true,
            isHevc = true,
        )
        if (sample.isEmpty()) return
        val info = MediaCodec.BufferInfo()
        info.offset = 0
        info.size = sample.size
        info.presentationTimeUs = ptsNormalizer.normalize(frame.presentationTimeUs)
        info.flags = if (HevcNalParser.containsIrap(annexB)) {
            MediaCodec.BUFFER_FLAG_KEY_FRAME
        } else {
            0
        }
        writeSample(ByteBuffer.wrap(sample), info)
        framesEncoded++
    }

    private fun startMuxerWithFormat(format: MediaFormat) {
        val mediaMuxer = muxer ?: return
        if (muxerStarted) return
        trackIndex = mediaMuxer.addTrack(format)
        mediaMuxer.start()
        muxerStarted = true
    }

    private fun writeSample(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        val mediaMuxer = muxer ?: return
        if (!muxerStarted || trackIndex < 0) return
        if (info.size <= 0) return
        mediaMuxer.writeSampleData(trackIndex, buffer, info)
        wroteSample = true
        muxedSamples++
    }

    private fun resetStatsLocked() {
        framesOffered = 0
        framesEncoded = 0
        framesDropped = 0
        muxedSamples = 0
    }

    private fun statsSummary(durationMs: Long): String {
        return "framesOffered=$framesOffered framesEncoded=$framesEncoded framesDropped=$framesDropped muxedSamples=$muxedSamples durationMs=$durationMs"
    }

    private fun abortLocked() {
        stopWorkerLocked()
        frameQueue.clear()
        runCatching { encoder?.stop() }
        encoder = null
        runCatching { pendingItem?.abort() }
        releaseMuxerLocked()
    }

    private fun releaseMuxerLocked() {
        runCatching { muxer?.release() }
        muxer = null
        runCatching { parcelFd?.close() }
        parcelFd = null
        pendingItem = null
        trackIndex = -1
        muxerStarted = false
        wroteSample = false
        hevcCsd.reset()
        ptsNormalizer.reset()
        frameQueue.clear()
    }

    companion object {
        private const val TAG = "GalleryVideoRecorder"
        private const val FRAME_QUEUE_CAPACITY = 3
        private const val MAX_NAME_ATTEMPTS = 5
    }
}
