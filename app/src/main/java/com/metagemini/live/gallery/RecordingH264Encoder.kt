package com.metagemini.live.gallery

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import com.metagemini.live.glasses.VideoFrameConverter
import java.nio.ByteBuffer

/**
 * YUV -> H.264 encoder used only for Gallery MP4 recording. Meeting Preview keeps its own
 * low-latency [com.metagemini.live.streaming.YuvH264Encoder] so USB streaming is unaffected.
 */
class RecordingH264Encoder(
    private val onFormat: (MediaFormat) -> Unit,
    private val onSample: (ByteBuffer, MediaCodec.BufferInfo) -> Unit,
) {
    private var codec: MediaCodec? = null
    private var width = 0
    private var height = 0
    private var colorFormat = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
    private var formatAnnounced = false
    private var lastPresentationTimeUs = 0L
    private var scaleBuffer: ByteArray? = null
    private var lastScaledFromWidth = 0
    private var lastScaledFromHeight = 0

    val trackWidth: Int
        get() = width
    val trackHeight: Int
        get() = height

    @Synchronized
    fun encodeI420(i420: ByteArray, frameWidth: Int, frameHeight: Int, presentationTimeUs: Long): Boolean {
        if (frameWidth <= 0 || frameHeight <= 0) return false
        if (codec == null) {
            if (!start(frameWidth, frameHeight)) return false
        }
        val mediaCodec = codec ?: return false
        val encodeBytes: ByteArray
        val encodeW: Int
        val encodeH: Int
        if (frameWidth != width || frameHeight != height) {
            val needed = I420Scaler.requiredSize(width, height)
            val scaled = scaleBuffer?.takeIf { it.size >= needed } ?: ByteArray(needed).also { scaleBuffer = it }
            try {
                I420Scaler.scaleI420(i420, frameWidth, frameHeight, scaled, width, height)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to scale ${frameWidth}x$frameHeight -> ${width}x$height: ${t.message}")
                return false
            }
            encodeBytes = scaled
            encodeW = width
            encodeH = height
            if (frameWidth != lastScaledFromWidth || frameHeight != lastScaledFromHeight) {
                lastScaledFromWidth = frameWidth
                lastScaledFromHeight = frameHeight
                Log.i(TAG, "Scaled recording frame ${frameWidth}x$frameHeight to locked ${width}x$height")
            }
        } else {
            encodeBytes = i420
            encodeW = frameWidth
            encodeH = frameHeight
        }
        return try {
            drain(mediaCodec, endOfStream = false, deadlineNs = 0L)
            var queued = false
            for (attempt in 0 until INPUT_RETRY_COUNT) {
                val inputIndex = mediaCodec.dequeueInputBuffer(INPUT_DEQUEUE_TIMEOUT_US)
                if (inputIndex >= 0) {
                    queued = queueInputFrame(
                        mediaCodec,
                        inputIndex,
                        encodeBytes,
                        encodeW,
                        encodeH,
                        presentationTimeUs,
                    )
                    if (queued) {
                        lastPresentationTimeUs = presentationTimeUs
                    }
                    break
                }
                drain(mediaCodec, endOfStream = false, deadlineNs = 0L, firstPollTimeoutUs = OUTPUT_RETRY_WAIT_US)
                if (attempt == INPUT_RETRY_COUNT - 1) {
                    Log.w(TAG, "Dropping recording frame: encoder input buffer unavailable after retries")
                }
            }
            drain(mediaCodec, endOfStream = false, deadlineNs = 0L)
            queued
        } catch (t: Throwable) {
            Log.w(TAG, "H.264 record encode failed: ${t.message}")
            false
        }
    }

    @Synchronized
    fun finish() {
        val mediaCodec = codec ?: return
        val deadlineNs = System.nanoTime() + EOS_TIMEOUT_NS
        try {
            var signaled = false
            while (!signaled && System.nanoTime() < deadlineNs) {
                val inputIndex = mediaCodec.dequeueInputBuffer(10_000)
                if (inputIndex >= 0) {
                    mediaCodec.queueInputBuffer(
                        inputIndex,
                        0,
                        0,
                        lastPresentationTimeUs,
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                    )
                    signaled = true
                }
            }
            if (!signaled) {
                Log.w(TAG, "Timed out waiting for encoder input buffer while signaling EOS")
            }
            drain(mediaCodec, endOfStream = true, deadlineNs = deadlineNs)
        } catch (t: Throwable) {
            Log.w(TAG, "H.264 record finish failed: ${t.message}")
        } finally {
            stop()
        }
    }

    @Synchronized
    fun stop() {
        val mediaCodec = codec
        codec = null
        formatAnnounced = false
        width = 0
        height = 0
        scaleBuffer = null
        lastScaledFromWidth = 0
        lastScaledFromHeight = 0
        if (mediaCodec != null) {
            runCatching { mediaCodec.stop() }
            runCatching { mediaCodec.release() }
        }
    }

    private fun queueInputFrame(
        mediaCodec: MediaCodec,
        inputIndex: Int,
        i420: ByteArray,
        frameWidth: Int,
        frameHeight: Int,
        presentationTimeUs: Long,
    ): Boolean {
        if (colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible) {
            val image = mediaCodec.getInputImage(inputIndex) ?: return false
            val planes = image.planes
            if (planes.size < 3) return false
            Yuv420PlaneCopy.copyI420ToPlanes(
                i420 = i420,
                width = frameWidth,
                height = frameHeight,
                yPlane = planes[0].buffer,
                yRowStride = planes[0].rowStride,
                yPixelStride = planes[0].pixelStride,
                uPlane = planes[1].buffer,
                uRowStride = planes[1].rowStride,
                uPixelStride = planes[1].pixelStride,
                vPlane = planes[2].buffer,
                vRowStride = planes[2].rowStride,
                vPixelStride = planes[2].pixelStride,
            )
            mediaCodec.queueInputBuffer(inputIndex, 0, i420.size, presentationTimeUs, 0)
            return true
        }

        val packed = packForColorFormat(i420, frameWidth, frameHeight) ?: return false
        val input = mediaCodec.getInputBuffer(inputIndex) ?: return false
        input.clear()
        input.put(packed)
        mediaCodec.queueInputBuffer(inputIndex, 0, packed.size, presentationTimeUs, 0)
        return true
    }

    private fun start(frameWidth: Int, frameHeight: Int): Boolean {
        if (codec != null) return true
        stop()
        return try {
            val mediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            colorFormat = pickColorFormat(mediaCodec)
            val format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC,
                frameWidth,
                frameHeight,
            )
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
            format.setInteger(MediaFormat.KEY_BIT_RATE, bitrateFor(frameWidth, frameHeight))
            format.setInteger(MediaFormat.KEY_FRAME_RATE, 15)
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            mediaCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            mediaCodec.start()
            codec = mediaCodec
            width = frameWidth
            height = frameHeight
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to start recording H.264 encoder", t)
            stop()
            false
        }
    }

    private fun drain(
        mediaCodec: MediaCodec,
        endOfStream: Boolean,
        deadlineNs: Long,
        firstPollTimeoutUs: Long = if (endOfStream) 10_000L else OUTPUT_FIRST_POLL_US,
    ) {
        val info = MediaCodec.BufferInfo()
        var timeoutUs = firstPollTimeoutUs
        while (true) {
            if (endOfStream && deadlineNs > 0L && System.nanoTime() >= deadlineNs) {
                Log.w(TAG, "Encoder EOS drain timed out")
                return
            }
            val index = mediaCodec.dequeueOutputBuffer(info, timeoutUs)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) return
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!formatAnnounced) {
                        formatAnnounced = true
                        onFormat(mediaCodec.outputFormat)
                    }
                }
                index >= 0 -> {
                    val output = mediaCodec.getOutputBuffer(index)
                    if (output != null && info.size > 0 &&
                        info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                    ) {
                        onSample(output, info)
                    }
                    mediaCodec.releaseOutputBuffer(index, false)
                    timeoutUs = 0L
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        return
                    }
                }
                else -> {
                    if (!endOfStream) return
                }
            }
        }
    }

    private fun pickColorFormat(mediaCodec: MediaCodec): Int {
        val caps = mediaCodec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val preferred = intArrayOf(
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
        )
        return preferred.firstOrNull { candidate -> caps.colorFormats.contains(candidate) }
            ?: MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
    }

    private fun packForColorFormat(i420: ByteArray, frameWidth: Int, frameHeight: Int): ByteArray? {
        val required = frameWidth * frameHeight * 3 / 2
        if (i420.size < required) return null
        if (colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) {
            return i420.copyOf(required)
        }
        val nv21 = VideoFrameConverter.i420ToNv21(i420, frameWidth, frameHeight)
        val frameSize = frameWidth * frameHeight
        var i = frameSize
        while (i + 1 < nv21.size) {
            val v = nv21[i]
            nv21[i] = nv21[i + 1]
            nv21[i + 1] = v
            i += 2
        }
        return nv21
    }

    private fun bitrateFor(frameWidth: Int, frameHeight: Int): Int {
        val pixels = frameWidth * frameHeight
        return (pixels * 4).coerceIn(1_000_000, 6_000_000)
    }

    companion object {
        private const val TAG = "RecordingH264Encoder"
        private const val EOS_TIMEOUT_NS = 2_000_000_000L
        private const val INPUT_RETRY_COUNT = 3
        private const val INPUT_DEQUEUE_TIMEOUT_US = 10_000L
        private const val OUTPUT_FIRST_POLL_US = 5_000L
        private const val OUTPUT_RETRY_WAIT_US = 8_000L
    }
}
