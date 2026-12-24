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
import java.util.ArrayDeque
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Records the live glasses camera stream to an MP4 in Movies/MetaGlasses.
 * Optional in-process AAC audio is mixed from the existing VoiceAudioEngine taps.
 */
class GalleryVideoRecorder(
    private val mediaStore: GalleryMediaStore,
    private val stateMachine: VideoRecordingStateMachine = VideoRecordingStateMachine(),
) : com.metagemini.live.glasses.VideoRecordingPort {

    private val lock = Any()
    private val hevcCsd = HevcParameterSetCollector()
    private val ptsNormalizer = RecordingPtsNormalizer()
    private val frameQueue = ArrayBlockingQueue<LiveRecordingFrame>(FRAME_QUEUE_CAPACITY)
    private val micQueue = ArrayBlockingQueue<ByteArray>(AUDIO_QUEUE_CAPACITY)
    private val aiQueue = ArrayBlockingQueue<ByteArray>(AUDIO_QUEUE_CAPACITY)
    private val workerRunning = AtomicBoolean(false)
    private val audioWorkerRunning = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "GalleryVideoRecorder").apply { isDaemon = true }
    }
    private val audioWorker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "GalleryAudioRecorder").apply { isDaemon = true }
    }

    private var pendingItem: PendingGalleryItem? = null
    private var parcelFd: ParcelFileDescriptor? = null
    private var muxer: MediaMuxer? = null
    private var encoder: RecordingH264Encoder? = null
    private var audioEncoder: RecordingAudioEncoder? = null
    private var audioMode: RecordingAudioMode = RecordingAudioMode.OFF
    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var muxerStarted = false
    private var wroteSample = false
    private var usingHevc = false
    private var hevcSawKeyframe = false
    private var hevcTrackWidth = 0
    private var hevcTrackHeight = 0
    private var videoFormat: MediaFormat? = null
    private var audioFormat: MediaFormat? = null
    private var recordingStartedAtMs = 0L
    private var firstVideoPtsUs = -1L
    private var lastVideoPtsUs = -1L
    private var framesOffered = 0
    private var framesEncoded = 0
    private var framesDropped = 0
    private var muxedSamples = 0
    private val pendingVideo = ArrayDeque<EncodedSample>()
    private val pendingAudio = ArrayDeque<EncodedSample>()

    override val isRecording: Boolean
        get() = stateMachine.isRecording

    val elapsedMs: Long
        get() = stateMachine.elapsedMs()

    fun setAudioMode(mode: RecordingAudioMode) {
        audioMode = mode
    }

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
                    if (audioMode.includesAudio) {
                        audioEncoder = RecordingAudioEncoder(
                            mode = audioMode,
                            onFormat = { format -> onAudioFormat(format) },
                            onSample = { buffer, info -> onAudioSample(buffer, info) },
                        ).also { it.start() }
                        startAudioWorkerLocked()
                    }
                    startWorkerLocked()
                    val audioNote = if (audioMode.includesAudio) " with ${audioMode.label}" else " (video only)"
                    Log.i(TAG, "Gallery recording started file=${pendingItem?.displayName} path=${pendingItem?.relativePath} audio=${audioMode.storageValue}")
                    decision.copy(message = "Video recording started. Saving MP4 to Gallery$audioNote.")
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

    fun offerMicPcm16k(pcm16k: ByteArray) {
        if (!stateMachine.isRecording || !audioMode.includesAudio || pcm16k.isEmpty()) return
        if (!micQueue.offer(pcm16k.copyOf())) {
            micQueue.poll()
            micQueue.offer(pcm16k.copyOf())
        }
    }

    fun offerAiPcm24k(pcm24k: ByteArray) {
        if (!stateMachine.isRecording || !audioMode.includesAiVoice || pcm24k.isEmpty()) return
        if (!aiQueue.offer(pcm24k.copyOf())) {
            aiQueue.poll()
            aiQueue.offer(pcm24k.copyOf())
        }
    }

    override suspend fun stop(reason: RecordingFinalizeReason): RecordingCommandResult {
        return withContext(Dispatchers.IO) {
            synchronized(lock) {
                stopWorkerLocked()
                stopAudioWorkerLocked()
                drainQueuedFramesLocked()
                drainQueuedAudioLocked()
                val begin = stateMachine.beginStop(reason)
                if (begin.alreadyInState && stateMachine.status == VideoRecordingStatus.IDLE) {
                    return@withContext begin
                }
                if (begin.alreadyInState && stateMachine.status == VideoRecordingStatus.FINALIZING) {
                    return@withContext begin
                }
                val durationMs = begin.durationMs
                val displayName = begin.displayName
                try {
                    audioEncoder?.finish()
                    audioEncoder = null
                    encoder?.finish()
                    encoder = null
                    maybeStartMuxerLocked(stopping = true)
                    flushPendingLocked()
                    val summary = statsSummary(durationMs)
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
                    Log.e(TAG, "Failed to finalize Gallery recording", t)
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
        audioWorker.shutdownNow()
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

    private fun startAudioWorkerLocked() {
        if (!audioWorkerRunning.compareAndSet(false, true)) return
        audioWorker.execute {
            while (audioWorkerRunning.get()) {
                val ai = aiQueue.poll()
                if (ai != null) {
                    synchronized(lock) {
                        if (stateMachine.isRecording) audioEncoder?.offerAiPcm24k(ai)
                    }
                }
                val mic = try {
                    micQueue.poll(20, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    break
                }
                if (mic != null) {
                    synchronized(lock) {
                        if (!stateMachine.isRecording) return@synchronized
                        audioEncoder?.offerMicPcm16k(mic)
                        maybeStartMuxerLocked(stopping = false)
                    }
                }
            }
        }
    }

    private fun stopWorkerLocked() {
        workerRunning.set(false)
    }

    private fun stopAudioWorkerLocked() {
        audioWorkerRunning.set(false)
    }

    private fun drainQueuedAudioLocked() {
        while (true) {
            val ai = aiQueue.poll() ?: break
            audioEncoder?.offerAiPcm24k(ai)
        }
        while (true) {
            val mic = micQueue.poll() ?: break
            audioEncoder?.offerMicPcm16k(mic)
        }
        maybeStartMuxerLocked(stopping = false)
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
                videoTrackIndex = -1
                audioTrackIndex = -1
                muxerStarted = false
                wroteSample = false
                usingHevc = false
                hevcSawKeyframe = false
                hevcTrackWidth = 0
                hevcTrackHeight = 0
                videoFormat = null
                audioFormat = null
                recordingStartedAtMs = System.currentTimeMillis()
                firstVideoPtsUs = -1L
                lastVideoPtsUs = -1L
                hevcCsd.reset()
                ptsNormalizer.reset()
                frameQueue.clear()
                micQueue.clear()
                aiQueue.clear()
                pendingVideo.clear()
                pendingAudio.clear()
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
            onFormat = { format -> onVideoFormat(format) },
            onSample = { buffer, info -> onVideoSample(buffer, info) },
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
        maybeStartMuxerLocked(stopping = false)
    }

    private fun offerHevc(frame: LiveRecordingFrame.Hevc) {
        usingHevc = true
        if (hevcTrackWidth == 0) {
            hevcTrackWidth = frame.width
            hevcTrackHeight = frame.height
        } else if (frame.width != hevcTrackWidth || frame.height != hevcTrackHeight) {
            Log.w(TAG, "Skipping HEVC frame ${frame.width}x${frame.height}; track locked at ${hevcTrackWidth}x$hevcTrackHeight")
            framesDropped++
            return
        }
        val annexB = HevcNalParser.normalizeToAnnexB(frame.data)
        hevcCsd.offer(annexB)
        if (videoFormat == null) {
            val csd = hevcCsd.complete() ?: return
            val format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_HEVC,
                hevcTrackWidth.coerceAtLeast(1),
                hevcTrackHeight.coerceAtLeast(1),
            )
            format.setByteBuffer("csd-0", ByteBuffer.wrap(csd))
            onVideoFormat(format)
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
        onVideoSample(ByteBuffer.wrap(sample), info)
        framesEncoded++
        maybeStartMuxerLocked(stopping = false)
    }

    private fun onVideoFormat(format: MediaFormat) {
        videoFormat = format
        maybeStartMuxerLocked(stopping = false)
    }

    private fun onAudioFormat(format: MediaFormat) {
        audioFormat = format
        maybeStartMuxerLocked(stopping = false)
    }

    private fun onVideoSample(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (info.size <= 0) return
        val copy = copySample(buffer, info)
        if (firstVideoPtsUs < 0L) firstVideoPtsUs = copy.ptsUs
        lastVideoPtsUs = copy.ptsUs
        if (!muxerStarted) {
            if (pendingVideo.size >= MAX_PENDING_SAMPLES) pendingVideo.removeFirst()
            pendingVideo.addLast(copy)
            maybeStartMuxerLocked(stopping = false)
            return
        }
        writeMuxedSample(videoTrackIndex, copy)
    }

    private fun onAudioSample(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (info.size <= 0) return
        val copy = copySample(buffer, info)
        if (!muxerStarted) {
            if (pendingAudio.size >= MAX_PENDING_SAMPLES) pendingAudio.removeFirst()
            pendingAudio.addLast(copy)
            maybeStartMuxerLocked(stopping = false)
            return
        }
        if (audioTrackIndex >= 0) {
            writeMuxedSample(audioTrackIndex, copy)
        }
    }

    private fun maybeStartMuxerLocked(stopping: Boolean) {
        if (muxerStarted) {
            flushPendingLocked()
            return
        }
        val elapsed = (System.currentTimeMillis() - recordingStartedAtMs).coerceAtLeast(0L)
        when (
            MuxerStartPolicy.decide(
                videoFormatReady = videoFormat != null,
                audioFormatReady = audioFormat != null,
                audioRequired = audioMode.includesAudio,
                elapsedMs = elapsed,
                stopping = stopping,
            )
        ) {
            MuxerStartDecision.WAIT -> return
            MuxerStartDecision.START_VIDEO_ONLY -> startMuxerLocked(includeAudio = false)
            MuxerStartDecision.START_WITH_AUDIO -> startMuxerLocked(includeAudio = true)
        }
    }

    private fun startMuxerLocked(includeAudio: Boolean) {
        val mediaMuxer = muxer ?: return
        val format = videoFormat ?: return
        if (muxerStarted) return
        videoTrackIndex = mediaMuxer.addTrack(format)
        audioTrackIndex = if (includeAudio && audioFormat != null) {
            mediaMuxer.addTrack(audioFormat!!)
        } else {
            -1
        }
        mediaMuxer.start()
        muxerStarted = true
        Log.i(TAG, "MediaMuxer started videoTrack=$videoTrackIndex audioTrack=$audioTrackIndex")
        flushPendingLocked()
    }

    private fun flushPendingLocked() {
        if (!muxerStarted) return
        while (pendingVideo.isNotEmpty()) {
            writeMuxedSample(videoTrackIndex, pendingVideo.removeFirst())
        }
        if (audioTrackIndex >= 0) {
            while (pendingAudio.isNotEmpty()) {
                writeMuxedSample(audioTrackIndex, pendingAudio.removeFirst())
            }
        } else {
            pendingAudio.clear()
        }
    }

    private fun writeMuxedSample(track: Int, sample: EncodedSample) {
        val mediaMuxer = muxer ?: return
        if (!muxerStarted || track < 0) return
        val info = MediaCodec.BufferInfo()
        info.offset = 0
        info.size = sample.bytes.size
        info.presentationTimeUs = sample.ptsUs
        info.flags = sample.flags
        mediaMuxer.writeSampleData(track, ByteBuffer.wrap(sample.bytes), info)
        wroteSample = true
        muxedSamples++
    }

    private fun copySample(buffer: ByteBuffer, info: MediaCodec.BufferInfo): EncodedSample {
        val bytes = ByteArray(info.size)
        val dup = buffer.duplicate()
        dup.position(info.offset)
        dup.get(bytes)
        return EncodedSample(bytes, info.presentationTimeUs, info.flags)
    }

    private fun resetStatsLocked() {
        framesOffered = 0
        framesEncoded = 0
        framesDropped = 0
        muxedSamples = 0
        firstVideoPtsUs = -1L
        lastVideoPtsUs = -1L
    }

    private fun statsSummary(durationMs: Long): String {
        val ptsSpanUs = if (firstVideoPtsUs >= 0L && lastVideoPtsUs >= firstVideoPtsUs) {
            lastVideoPtsUs - firstVideoPtsUs
        } else {
            0L
        }
        return "framesOffered=$framesOffered framesEncoded=$framesEncoded framesDropped=$framesDropped " +
            "muxedSamples=$muxedSamples durationMs=$durationMs ptsSpanUs=$ptsSpanUs ptsSpanMs=${ptsSpanUs / 1000L}"
    }

    private fun abortLocked() {
        stopWorkerLocked()
        stopAudioWorkerLocked()
        frameQueue.clear()
        micQueue.clear()
        aiQueue.clear()
        runCatching { audioEncoder?.stop() }
        audioEncoder = null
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
        videoTrackIndex = -1
        audioTrackIndex = -1
        muxerStarted = false
        wroteSample = false
        videoFormat = null
        audioFormat = null
        hevcCsd.reset()
        ptsNormalizer.reset()
        frameQueue.clear()
        micQueue.clear()
        aiQueue.clear()
        pendingVideo.clear()
        pendingAudio.clear()
    }

    private data class EncodedSample(
        val bytes: ByteArray,
        val ptsUs: Long,
        val flags: Int,
    )

    companion object {
        private const val TAG = "GalleryVideoRecorder"
        private const val FRAME_QUEUE_CAPACITY = 3
        private const val AUDIO_QUEUE_CAPACITY = 16
        private const val MAX_NAME_ATTEMPTS = 5
        private const val MAX_PENDING_SAMPLES = 48
    }
}
