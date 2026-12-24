package com.metagemini.live.gallery

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.ParcelFileDescriptor
import android.util.Log
import com.metagemini.live.glasses.HevcNalParser
import com.metagemini.live.glasses.HevcParameterSetCollector
import com.metagemini.live.glasses.LiveRecordingFrame
import java.nio.ByteBuffer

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

    private var pendingItem: PendingGalleryItem? = null
    private var parcelFd: ParcelFileDescriptor? = null
    private var muxer: MediaMuxer? = null
    private var encoder: RecordingH264Encoder? = null
    private var trackIndex = -1
    private var muxerStarted = false
    private var wroteSample = false
    private var firstPtsUs = -1L
    private var usingHevc = false
    private var hevcSawKeyframe = false

    override val isRecording: Boolean
        get() = stateMachine.isRecording

    val elapsedMs: Long
        get() = stateMachine.elapsedMs()

    override fun start(cameraAvailable: Boolean, liveSessionActive: Boolean): RecordingCommandResult {
        synchronized(lock) {
            val decision = stateMachine.start(cameraAvailable, liveSessionActive)
            if (!decision.ok || decision.alreadyInState) {
                return decision
            }
            return try {
                openPendingOutput(decision.displayName ?: GalleryMediaNames.videoFileName(System.currentTimeMillis()))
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

    fun offerFrame(frame: LiveRecordingFrame) {
        synchronized(lock) {
            if (!stateMachine.isRecording) return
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

    override fun stop(reason: RecordingFinalizeReason): RecordingCommandResult {
        synchronized(lock) {
            val begin = stateMachine.beginStop(reason)
            if (begin.alreadyInState && stateMachine.status == VideoRecordingStatus.IDLE) {
                return begin
            }
            if (begin.alreadyInState && stateMachine.status == VideoRecordingStatus.FINALIZING) {
                return begin
            }
            val durationMs = begin.durationMs
            val displayName = begin.displayName
            return try {
                encoder?.finish()
                encoder = null
                val published = wroteSample && muxerStarted
                if (published) {
                    runCatching { muxer?.stop() }
                    pendingItem?.publish()
                } else {
                    pendingItem?.abort()
                }
                releaseMuxerLocked()
                stateMachine.markIdle()
                if (published) {
                    RecordingCommandResult(
                        ok = true,
                        status = VideoRecordingStatus.IDLE,
                        message = "Saved ${durationMs / 1000.0}s video to Gallery as Movies/MetaGlasses/${displayName ?: "video.mp4"}.",
                        durationMs = durationMs,
                        displayName = displayName,
                    )
                } else {
                    RecordingCommandResult(
                        ok = reason != RecordingFinalizeReason.USER_STOP,
                        status = VideoRecordingStatus.IDLE,
                        message = "Recording stopped before any video frames were written; Gallery entry discarded.",
                        durationMs = durationMs,
                        displayName = displayName,
                    )
                }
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

    fun release() {
        stop(RecordingFinalizeReason.STOP_LIVE_SESSION)
    }

    private fun openPendingOutput(displayName: String) {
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
        firstPtsUs = -1L
        usingHevc = false
        hevcSawKeyframe = false
        hevcCsd.reset()
    }

    private fun offerYuv(frame: LiveRecordingFrame.Yuv) {
        if (usingHevc) return
        val encoder = encoder ?: RecordingH264Encoder(
            onFormat = { format -> startMuxerWithFormat(format) },
            onSample = { buffer, info -> writeSample(buffer, info) },
        ).also { encoder = it }
        encoder.encodeI420(frame.i420, frame.width, frame.height, normalizePts(frame.presentationTimeUs))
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
        val sample = AnnexBSampleConverter.toLengthPrefixed(
            annexB = annexB,
            dropParameterSets = true,
            isHevc = true,
        )
        if (sample.isEmpty()) return
        val info = MediaCodec.BufferInfo()
        info.offset = 0
        info.size = sample.size
        info.presentationTimeUs = normalizePts(frame.presentationTimeUs)
        info.flags = if (HevcNalParser.containsIrap(annexB)) {
            MediaCodec.BUFFER_FLAG_KEY_FRAME
        } else {
            0
        }
        writeSample(ByteBuffer.wrap(sample), info)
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
    }

    private fun normalizePts(presentationTimeUs: Long): Long {
        val pts = if (presentationTimeUs > 0L) presentationTimeUs else System.nanoTime() / 1000L
        if (firstPtsUs < 0L) {
            firstPtsUs = pts
        }
        return (pts - firstPtsUs).coerceAtLeast(0L)
    }

    private fun abortLocked() {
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
    }

    companion object {
        private const val TAG = "GalleryVideoRecorder"
    }
}
