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

    @Synchronized
    fun encodeI420(i420: ByteArray, frameWidth: Int, frameHeight: Int, presentationTimeUs: Long) {
        if (frameWidth <= 0 || frameHeight <= 0) return
        if (codec == null || width != frameWidth || height != frameHeight) {
            if (!start(frameWidth, frameHeight)) return
        }
        val mediaCodec = codec ?: return
        val nv12 = i420ToNv12(i420, frameWidth, frameHeight) ?: return
        try {
            val inputIndex = mediaCodec.dequeueInputBuffer(10_000)
            if (inputIndex >= 0) {
                val input = mediaCodec.getInputBuffer(inputIndex) ?: return
                input.clear()
                input.put(nv12)
                mediaCodec.queueInputBuffer(inputIndex, 0, nv12.size, presentationTimeUs, 0)
            }
            drain(mediaCodec, endOfStream = false)
        } catch (t: Throwable) {
            Log.w(TAG, "H.264 record encode failed: ${t.message}")
        }
    }

    @Synchronized
    fun finish() {
        val mediaCodec = codec ?: return
        try {
            val inputIndex = mediaCodec.dequeueInputBuffer(50_000)
            if (inputIndex >= 0) {
                mediaCodec.queueInputBuffer(
                    inputIndex,
                    0,
                    0,
                    0,
                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                )
            }
            drain(mediaCodec, endOfStream = true)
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
        if (mediaCodec != null) {
            runCatching { mediaCodec.stop() }
            runCatching { mediaCodec.release() }
        }
    }

    private fun start(frameWidth: Int, frameHeight: Int): Boolean {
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

    private fun drain(mediaCodec: MediaCodec, endOfStream: Boolean) {
        val info = MediaCodec.BufferInfo()
        val timeoutUs = if (endOfStream) 50_000L else 0L
        while (true) {
            val index = mediaCodec.dequeueOutputBuffer(info, timeoutUs)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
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
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        return
                    }
                }
                else -> return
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
            ?: MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
    }

    private fun i420ToNv12(i420: ByteArray, frameWidth: Int, frameHeight: Int): ByteArray? {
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
    }
}
